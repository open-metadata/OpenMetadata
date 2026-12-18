/*
 *  Copyright 2025 Collate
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

package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ForbiddenException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.PageBodyTextContributor;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Pins {@link GetEntityTool#cleanEntityResponse}. The entity-level description must always be
 * returned in full (this is the detail tool — the one place full text is reachable after search
 * truncates), while per-column descriptions, schema DDL and dbt SQL — the wide-table multipliers —
 * are truncated. The {@code extension} field (custom properties, #28594 contract) must survive at
 * both table and column level.
 */
class GetEntityToolTest {
  static final String GIT_TOKEN = "ghp_rawGitToken123";

  @Test
  void contentOnlyPreservesViewBasicAuthorization() throws Exception {
    String fqn = "Knowledge.Article";
    Page page =
        new Page()
            .withId(java.util.UUID.randomUUID())
            .withName("Article")
            .withFullyQualifiedName(fqn)
            .withDescription("full article body");
    Authorizer authorizer = mock(Authorizer.class);
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.getEntityByName(Entity.PAGE, fqn, "", Include.NON_DELETED))
          .thenReturn(page);
      result =
          new GetEntityTool()
              .execute(
                  authorizer,
                  securityContext,
                  Map.of("entityType", Entity.PAGE, "fqn", fqn, "include", List.of("content")));
    }

    ArgumentCaptor<OperationContext> operation = ArgumentCaptor.forClass(OperationContext.class);
    ArgumentCaptor<ResourceContextInterface> resource =
        ArgumentCaptor.forClass(ResourceContextInterface.class);
    verify(authorizer, times(1)).authorize(any(), operation.capture(), resource.capture());
    assertEquals(
        List.of(MetadataOperation.VIEW_BASIC),
        operation.getValue().getOperations(resource.getValue()));
    assertEquals(Entity.PAGE, result.get("entityType"));
    assertEquals(fqn, result.get("fullyQualifiedName"));
    assertThat(castMap(result.get("content")).get("content")).isEqualTo("full article body");
    assertThat(result).doesNotContainKey("description");
  }

  @ParameterizedTest
  @ValueSource(strings = {"markdown", "json"})
  void contentOnlyStripsInlineImagesAndPresentationalMarkup(String format) throws Exception {
    String fqn = "Knowledge.Architecture";
    String diagram = "iVBORw0KGgoAAAANSUhEUg" + "A".repeat(20_000) + "ErkJggg==";
    Page page =
        new Page()
            .withId(UUID.randomUUID())
            .withName("Architecture")
            .withFullyQualifiedName(fqn)
            .withDescription(
                "<p class=\"om-p\" style=\"color:red\">Semantic layer overview.</p>"
                    + "<p><img src=\"data:image/png;base64,"
                    + diagram
                    + "\" alt=\"Architecture\"></p>"
                    + "<p><img src=\"https://cdn.example.com/diagram.png\"></p>"
                    + "<p>Uses <a data-entitytype=\"table\" data-fqn=\"svc.db.sch.orders\""
                    + " class=\"om-mention\">Orders</a>.</p>");
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.getEntityByName(Entity.PAGE, fqn, "", Include.NON_DELETED))
          .thenReturn(page);
      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  mock(CatalogSecurityContext.class),
                  Map.of(
                      "entityType",
                      Entity.PAGE,
                      "fqn",
                      fqn,
                      "include",
                      List.of("content"),
                      "format",
                      format));
    }

    String content = (String) castMap(result.get("content")).get("content");
    assertThat(content)
        .contains("Semantic layer overview.")
        .contains("data-fqn=\"svc.db.sch.orders\"")
        .doesNotContain("base64")
        .doesNotContain(diagram)
        .doesNotContain("<img")
        .doesNotContain("diagram.png")
        .doesNotContain("class=")
        .doesNotContain("style=");
    assertThat(content.length()).isLessThan(300);
  }

  @Test
  void combinedIncludeContentStripsInlineImages() throws Exception {
    String fqn = "Knowledge.Runbook";
    String diagram = "A".repeat(10_000);
    Page page =
        new Page()
            .withId(UUID.randomUUID())
            .withName("Runbook")
            .withFullyQualifiedName(fqn)
            .withDescription(
                "<p>Restart the worker.</p><p><img src=\"data:image/png;base64,"
                    + diagram
                    + "\"></p>");
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.getEntityByName(eq(Entity.PAGE), eq(fqn), anyString(), any()))
          .thenReturn(page);
      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContextFor("alice"),
                  Map.of(
                      "entityType",
                      Entity.PAGE,
                      "fqn",
                      fqn,
                      "include",
                      List.of("quality", "content")));
    }

    String content = (String) castMap(result.get("content")).get("content");
    assertThat(content)
        .contains("Restart the worker.")
        .doesNotContain("base64")
        .doesNotContain("<img");
  }

  @ParameterizedTest
  @ValueSource(strings = {"markdown", "json"})
  void contentQueryPassagesStripInlineImagesAndDropImageOnlyChunks(String format) throws Exception {
    String fqn = "Knowledge.DiagramGuide";
    String diagram = "iVBORw0KGgoAAAANSUhEUg";
    Page page =
        new Page()
            .withId(UUID.randomUUID())
            .withName("DiagramGuide")
            .withFullyQualifiedName(fqn)
            .withDescription(
                "<p>Matched passage: x &gt;&#61; 1.</p><img src=\"data:image/png;base64,"
                    + diagram
                    + "\">");
    CatalogSecurityContext securityContext = securityContextFor("alice");
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    OpenSearchVectorService vectorService = mock(OpenSearchVectorService.class);
    when(vectorService.searchChunksByParent(page.getId().toString(), "diagram", 3))
        .thenReturn(
            List.of(
                PageBodyTextContributor.INSTANCE.extractor().extract(page),
                "<img src=\"data:image/png;base64," + diagram + "\">"));
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<OpenSearchVectorService> vectors = mockStatic(OpenSearchVectorService.class)) {
      vectors.when(OpenSearchVectorService::getInstance).thenReturn(vectorService);
      entities
          .when(() -> Entity.getEntityByName(Entity.PAGE, fqn, "", Include.NON_DELETED))
          .thenReturn(page);
      entities.when(Entity::getSearchRepository).thenReturn(searchRepository);

      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContext,
                  Map.of(
                      "entityType",
                      Entity.PAGE,
                      "fqn",
                      fqn,
                      "include",
                      List.of("content"),
                      "query",
                      "diagram",
                      "format",
                      format));
    }

    Map<String, Object> contentMap = castMap(result.get("content"));
    if ("json".equals(format)) {
      @SuppressWarnings("unchecked")
      List<String> passages = (List<String>) contentMap.get("passages");
      assertThat(passages).hasSize(1);
      assertThat(passages.getFirst())
          .contains("Matched passage: x >= 1.")
          .doesNotContain("base64")
          .doesNotContain("<img");
    } else {
      String rendered = (String) contentMap.get("content");
      assertThat(rendered)
          .contains("Matched passage: x >= 1.")
          .doesNotContain("base64")
          .doesNotContain("<img")
          .doesNotContain("---");
    }
  }

  @Test
  void contentQueryFallsBackToSanitizedBodyWhenAllPassagesWereImageOnly() throws Exception {
    String fqn = "Knowledge.OnlyImageChunks";
    Page page =
        new Page()
            .withId(UUID.randomUUID())
            .withName("OnlyImageChunks")
            .withFullyQualifiedName(fqn)
            .withDescription(
                "<p>Sanitized fallback body.</p><img src=\"data:image/png;base64,AAAA\">");
    CatalogSecurityContext securityContext = securityContextFor("alice");
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    OpenSearchVectorService vectorService = mock(OpenSearchVectorService.class);
    when(vectorService.searchChunksByParent(page.getId().toString(), "diagram", 3))
        .thenReturn(List.of("<img src=\"data:image/png;base64,BBBB\">"));
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<OpenSearchVectorService> vectors = mockStatic(OpenSearchVectorService.class)) {
      vectors.when(OpenSearchVectorService::getInstance).thenReturn(vectorService);
      entities
          .when(() -> Entity.getEntityByName(Entity.PAGE, fqn, "", Include.NON_DELETED))
          .thenReturn(page);
      entities.when(Entity::getSearchRepository).thenReturn(searchRepository);

      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContext,
                  Map.of(
                      "entityType",
                      Entity.PAGE,
                      "fqn",
                      fqn,
                      "include",
                      List.of("content"),
                      "query",
                      "diagram"));
    }

    String rendered = (String) castMap(result.get("content")).get("content");
    assertThat(rendered)
        .contains("Sanitized fallback body.")
        .doesNotContain("base64")
        .doesNotContain("<img");
  }

  @Test
  void contentQueryReturnsIndexedMetricSqlVerbatim() throws Exception {
    String fqn = "net_revenue";
    String sql = "SELECT SUM(amount) FROM orders WHERE amount <b AND b> 0";
    Metric metric =
        new Metric()
            .withId(UUID.randomUUID())
            .withName(fqn)
            .withFullyQualifiedName(fqn)
            .withDescription("<p>Gross revenue</p>")
            .withMetricExpression(new MetricExpression().withCode("SELECT amount FROM orders"));
    CatalogSecurityContext securityContext = securityContextFor("alice");
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    OpenSearchVectorService vectorService = mock(OpenSearchVectorService.class);
    when(vectorService.searchChunksByParent(metric.getId().toString(), "amount", 3))
        .thenReturn(List.of(sql));
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<OpenSearchVectorService> vectors = mockStatic(OpenSearchVectorService.class)) {
      vectors.when(OpenSearchVectorService::getInstance).thenReturn(vectorService);
      entities
          .when(() -> Entity.getEntityByName(Entity.METRIC, fqn, "", Include.NON_DELETED))
          .thenReturn(metric);
      entities.when(Entity::getSearchRepository).thenReturn(searchRepository);

      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContext,
                  Map.of(
                      "entityType",
                      Entity.METRIC,
                      "fqn",
                      fqn,
                      "include",
                      List.of("content"),
                      "query",
                      "amount"));
    }

    String rendered = (String) castMap(result.get("content")).get("content");
    assertThat(rendered).isEqualTo(sql);
  }

  /** A call with neither a batch nor an entity is the caller's mistake, not a backend fault. */
  @Test
  void missingEntityIsRejectedAsABadRequest() {
    IllegalArgumentException rejected =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new GetEntityTool()
                    .execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), Map.of()));

    assertThat(rejected.getMessage()).contains("'entityType' is required");
    assertEquals(400, DefaultToolContext.resolveStatusCode(rejected));
  }

  /**
   * A context memory's visibility comes from its own shareConfig rather than from a role or policy,
   * so a read by name applies that rule on top of the operation check - the same answer the REST
   * endpoint gives.
   */
  @Test
  void plainReadDeniesAnotherUsersPrivateMemory() {
    String fqn = "alices-private-note";
    ContextMemory memory = privateMemoryOwnedBy("alice", fqn);
    CatalogSecurityContext securityContext = securityContextFor("bob");

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> subjects = mockStatic(DefaultAuthorizer.class)) {
      entities
          .when(
              () -> Entity.getEntityByName(eq(Entity.CONTEXT_MEMORY), eq(fqn), anyString(), any()))
          .thenReturn(memory);
      subjects
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(new User().withName("bob"), null, null));

      assertThrows(
          ForbiddenException.class,
          () ->
              new GetEntityTool()
                  .execute(
                      mock(Authorizer.class),
                      securityContext,
                      Map.of("entityType", Entity.CONTEXT_MEMORY, "fqn", fqn)));
    }
  }

  @Test
  void contentReadDeniesAnotherUsersPrivateMemory() {
    String fqn = "alices-private-note";
    ContextMemory memory = privateMemoryOwnedBy("alice", fqn);
    CatalogSecurityContext securityContext = securityContextFor("bob");

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> subjects = mockStatic(DefaultAuthorizer.class)) {
      entities
          .when(
              () -> Entity.getEntityByName(eq(Entity.CONTEXT_MEMORY), eq(fqn), anyString(), any()))
          .thenReturn(memory);
      subjects
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(new User().withName("bob"), null, null));

      assertThrows(
          ForbiddenException.class,
          () ->
              new GetEntityTool()
                  .execute(
                      mock(Authorizer.class),
                      securityContext,
                      Map.of(
                          "entityType",
                          Entity.CONTEXT_MEMORY,
                          "fqn",
                          fqn,
                          "include",
                          List.of("content"))));
    }
  }

  /**
   * The regression guard for the fetch itself: owners is a relationship field, absent unless the
   * read asks for it, and an ownerless memory reads as nobody's - which would deny the owner their
   * own private memory.
   */
  @Test
  void contentReadFetchesOwnersSoTheOwnerKeepsReadingTheirOwnPrivateMemory() throws Exception {
    String fqn = "alices-private-note";
    ContextMemory memory = privateMemoryOwnedBy("alice", fqn);
    CatalogSecurityContext securityContext = securityContextFor("alice");
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<DefaultAuthorizer> subjects = mockStatic(DefaultAuthorizer.class)) {
      entities
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.CONTEXT_MEMORY, fqn, Entity.FIELD_OWNERS, Include.NON_DELETED))
          .thenReturn(memory);
      subjects
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(new User().withName("alice"), null, null));

      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContext,
                  Map.of(
                      "entityType",
                      Entity.CONTEXT_MEMORY,
                      "fqn",
                      fqn,
                      "include",
                      List.of("content")));
    }

    assertThat(castMap(result.get("content")).get("content")).isEqualTo("the secret answer");
  }

  /**
   * A workflow definition's sink credentials sit in a free-form sinkConfig that the generic entity
   * read returns as stored; the MCP read path masks them the way the REST resource does.
   */
  @Test
  void entityDetailsMaskWorkflowSinkSecrets() throws Exception {
    String fqn = "gitExport";
    Map<String, Object> result;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.WORKFLOW_DEFINITION), eq(fqn), anyString(), any()))
          .thenReturn(gitSinkWorkflow(fqn));
      result =
          new GetEntityTool()
              .execute(
                  mock(Authorizer.class),
                  securityContextFor("alice"),
                  Map.of("entityType", Entity.WORKFLOW_DEFINITION, "fqn", fqn));
    }

    JsonNode sinkConfig = JsonUtils.valueToTree(result).at("/nodes/0/config/sinkConfig");
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, sinkConfig.at("/credentials/token").asText());
    assertEquals("https://github.com/org/repo.git", sinkConfig.at("/repositoryUrl").asText());
    assertThat(JsonUtils.pojoToJson(result)).doesNotContain(GIT_TOKEN);
  }

  static WorkflowDefinition gitSinkWorkflow(String name) {
    String json =
        """
        {
          "id": "%s",
          "name": "%s",
          "fullyQualifiedName": "%s",
          "nodes": [
            {
              "type": "automatedTask",
              "subType": "sinkTask",
              "name": "gitSink",
              "config": {
                "sinkType": "git",
                "sinkConfig": {
                  "repositoryUrl": "https://github.com/org/repo.git",
                  "credentials": {"type": "token", "token": "%s"}
                }
              }
            }
          ]
        }
        """
            .formatted(UUID.randomUUID(), name, name, GIT_TOKEN);
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  private static ContextMemory privateMemoryOwnedBy(String owner, String fqn) {
    return new ContextMemory()
        .withId(java.util.UUID.randomUUID())
        .withName(fqn)
        .withFullyQualifiedName(fqn)
        .withAnswer("the secret answer")
        .withOwners(
            List.of(
                new EntityReference()
                    .withId(java.util.UUID.randomUUID())
                    .withType(Entity.USER)
                    .withName(owner)
                    .withFullyQualifiedName(owner)))
        .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
  }

  private static CatalogSecurityContext securityContextFor(String userName) {
    Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn(userName);
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(principal);
    return securityContext;
  }

  private static Map<String, Object> column(String name, String description) {
    Map<String, Object> column = new HashMap<>();
    column.put("name", name);
    column.put("dataType", "VARCHAR");
    if (description != null) {
      column.put("description", description);
    }
    return column;
  }

  @Test
  void sourceLifeCycleIsReturnedWithoutItsUpdateTime() {
    Map<String, Object> entity = new HashMap<>();
    entity.put(
        "lifeCycle",
        Map.of("created", Map.of("timestamp", 1763489941262L), "updated", Map.of("timestamp", 1L)));

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned.get("lifeCycle"))
        .isEqualTo(
            Map.of(
                "created", Map.of("timestamp", 1763489941262L, "utc", "2025-11-18T18:19:01.262Z")));

    final Map<String, Object> onlyUpdated = new HashMap<>();
    onlyUpdated.put("lifeCycle", Map.of("updated", Map.of("timestamp", 1L)));
    assertThat(GetEntityTool.cleanEntityResponse(Entity.TABLE, onlyUpdated))
        .doesNotContainKey("lifeCycle");
  }

  @Test
  void entityDescriptionIsNeverTruncated() {
    Map<String, Object> entity = new HashMap<>();
    String longDescription = "d".repeat(5_000);
    entity.put("description", longDescription);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned.get("description")).isEqualTo(longDescription);
    assertThat(cleaned).doesNotContainKey("columnDescriptionsTruncated");
  }

  @Test
  void longColumnDescriptionsAreReturnedInFull() {
    Map<String, Object> entity = new HashMap<>();
    String longDescription = "x".repeat(5_000);
    entity.put("columns", List.of(column("a", longDescription), column("b", "short")));

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned).doesNotContainKey("columnDescriptionsTruncated");
    assertThat(castMap(columnsOf(cleaned).get(0)).get("description")).isEqualTo(longDescription);
  }

  @Test
  void nestedChildColumnDescriptionsAreReturnedInFull() {
    String longDescription = "y".repeat(4_000);
    Map<String, Object> child = column("inner", longDescription);
    Map<String, Object> parent = column("outer", "short");
    parent.put("children", List.of(child));
    Map<String, Object> entity = new HashMap<>();
    entity.put("columns", List.of(parent));

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned).doesNotContainKey("columnDescriptionsTruncated");
    assertThat(child.get("description")).isEqualTo(longDescription);
  }

  @Test
  void extensionSurvivesAtTableAndColumnLevel() {
    Map<String, Object> column = column("a", "short");
    column.put("extension", Map.of("colProp", "v"));
    Map<String, Object> entity = new HashMap<>();
    entity.put("extension", Map.of("tableProp", "v"));
    entity.put("columns", List.of(column));

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned.get("extension")).isEqualTo(Map.of("tableProp", "v"));
    assertThat(column.get("extension")).isEqualTo(Map.of("colProp", "v"));
  }

  @Test
  void noiseAndVectorFieldsAreRemoved() {
    Map<String, Object> entity = new HashMap<>();
    entity.put("incrementalChangeDescription", Map.of("fieldsAdded", List.of()));
    entity.put("changeDescription", Map.of());
    entity.put("embedding", List.of(0.1, 0.2));
    entity.put("textToEmbed", "blob");
    entity.put("name", "orders");

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned)
        .doesNotContainKeys(
            "incrementalChangeDescription", "changeDescription", "embedding", "textToEmbed")
        .containsKey("name");
  }

  @Test
  void realisticSchemaDefinitionIsReturnedInFull() {
    String ddl = "CREATE TABLE orders (".repeat(700);
    Map<String, Object> entity = new HashMap<>();
    entity.put("schemaDefinition", ddl);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned.get("schemaDefinition")).isEqualTo(ddl);
    assertThat(cleaned).doesNotContainKey("schemaDefinitionTruncated");
  }

  @Test
  void schemaDefinitionBeyondSafetyValveIsCappedWithFlag() {
    Map<String, Object> entity = new HashMap<>();
    entity.put("schemaDefinition", "CREATE TABLE orders (".repeat(1_600));

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat((String) cleaned.get("schemaDefinition")).hasSize(30_003).endsWith("...");
    assertThat(cleaned.get("schemaDefinitionTruncated")).isEqualTo(Boolean.TRUE);
  }

  @Test
  void realisticDataModelSqlIsReturnedInFull() {
    Map<String, Object> dataModel = new HashMap<>();
    String sql = "SELECT col FROM upstream JOIN dim USING(k) ".repeat(200);
    dataModel.put("sql", sql);
    Map<String, Object> entity = new HashMap<>();
    entity.put("dataModel", dataModel);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(castMap(cleaned.get("dataModel")).get("sql")).isEqualTo(sql);
    assertThat(castMap(cleaned.get("dataModel"))).doesNotContainKey("sqlTruncated");
  }

  @Test
  void dataModelSqlBeyondSafetyValveIsCappedWithFlag() {
    Map<String, Object> dataModel = new HashMap<>();
    dataModel.put("sql", "SELECT 1 FROM t ".repeat(2_000));
    dataModel.put("rawSql", "SELECT 2 FROM t ".repeat(2_000));
    Map<String, Object> entity = new HashMap<>();
    entity.put("dataModel", dataModel);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    Map<String, Object> cleanedModel = castMap(cleaned.get("dataModel"));
    assertThat((String) cleanedModel.get("sql")).hasSize(30_003).endsWith("...");
    assertThat((String) cleanedModel.get("rawSql")).hasSize(30_003).endsWith("...");
    assertThat(cleanedModel.get("sqlTruncated")).isEqualTo(Boolean.TRUE);
  }

  @Test
  void schemaAndModelSqlShareOneBudgetSoTheirCombinedSizeStaysBounded() {
    Map<String, Object> dataModel = new HashMap<>();
    dataModel.put("sql", "SELECT 1 FROM t ".repeat(4_000));
    dataModel.put("rawSql", "SELECT 2 FROM t ".repeat(4_000));
    Map<String, Object> entity = new HashMap<>();
    entity.put("schemaDefinition", "CREATE TABLE orders (".repeat(3_000));
    entity.put("dataModel", dataModel);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    String schema = (String) cleaned.get("schemaDefinition");
    Map<String, Object> model = castMap(cleaned.get("dataModel"));
    String sql = (String) model.get("sql");
    String rawSql = (String) model.get("rawSql");
    assertThat(schema).hasSize(30_003);
    assertThat(sql).hasSize(30_003);
    assertThat(rawSql).isEqualTo("...");
    assertThat(schema.length() + sql.length() + rawSql.length()).isLessThanOrEqualTo(61_000);
    assertThat(cleaned.get("schemaDefinitionTruncated")).isEqualTo(Boolean.TRUE);
    assertThat(model.get("sqlTruncated")).isEqualTo(Boolean.TRUE);
  }

  @ParameterizedTest
  @CsvSource({"45000,45000", "150000,60000"})
  void dashboardModelSqlRetainsTheLargestAllowedPrefix(int length, int prefixLength)
      throws Exception {
    DashboardDataModel model = dashboardModel("dash.model", "x".repeat(length));
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubRead(entities, Entity.DASHBOARD_DATA_MODEL, model);

      Map<String, Object> response =
          readDetails(
              Map.of(
                  "entityType", Entity.DASHBOARD_DATA_MODEL, "fqn", model.getFullyQualifiedName()));

      if (length == prefixLength) {
        assertThat(response).containsEntry("sql", model.getSql()).doesNotContainKey("sqlTruncated");
      } else {
        assertThat(response)
            .containsEntry("sql", model.getSql().substring(0, prefixLength) + "...")
            .containsEntry("sqlTruncated", true);
      }
    }
  }

  @Test
  void dashboardModelSqlBudgetCountsJsonEscapes() {
    String piece = "\"" + (char) 1;
    Map<String, Object> response =
        GetEntityTool.cleanEntityResponse(
            Entity.DASHBOARD_DATA_MODEL, Map.of("sql", piece.repeat(9_000)));
    String sql = piece.repeat(7_500) + "...";

    assertThat(response).containsEntry("sql", sql).containsEntry("sqlTruncated", true);
    assertThat(McpResponseTrim.serializedLength(sql)).isEqualTo(60_005);
  }

  @Test
  void storedProcedureCapsNestedAndLegacyCodeInTheirOwnObjects() {
    String code = "x".repeat(45_000);
    Map<String, Object> response =
        GetEntityTool.cleanEntityResponse(
            Entity.STORED_PROCEDURE,
            Map.of("storedProcedureCode", new HashMap<>(Map.of("code", code)), "code", code));

    assertThat(response)
        .containsEntry("code", "x".repeat(30_000) + "...")
        .containsEntry("codeTruncated", true);
    assertThat(castMap(response.get("storedProcedureCode")))
        .containsEntry("code", "x".repeat(30_000) + "...")
        .containsEntry("codeTruncated", true);
  }

  @Test
  void governanceControlCodeIsKeptInFull() {
    String code = "x".repeat(45_000);
    assertThat(GetEntityTool.cleanEntityResponse(Entity.AI_FRAMEWORK_CONTROL, Map.of("code", code)))
        .containsExactlyEntriesOf(Map.of("code", code));
  }

  @Test
  void querySqlIsCappedAndFlagged() {
    assertThat(GetEntityTool.cleanEntityResponse(Entity.QUERY, Map.of("query", "x".repeat(45_000))))
        .containsEntry("query", "x".repeat(30_000) + "...")
        .containsEntry("queryTruncated", true);
  }

  @Test
  void pipelineTasksDrawFromOneAllowanceAndFlagOnlyTruncatedTasks() {
    String shortSql = "a".repeat(25_000);
    String longSql = "b".repeat(45_000);
    List<Map<String, Object>> tasks =
        List.of(
            new HashMap<>(Map.of("taskSQL", shortSql)),
            new HashMap<>(Map.of("taskSQL", longSql)),
            new HashMap<>(Map.of("taskSQL", longSql)),
            new HashMap<>(Map.of("taskSQL", longSql)));
    Map<String, Object> response =
        GetEntityTool.cleanEntityResponse(Entity.PIPELINE, Map.of("tasks", tasks));

    assertThat(response).doesNotContainKey("taskSQLTruncated");
    JsonNode taskData = JsonUtils.valueToTree(response).path("tasks");
    assertThat(taskData.get(0)).isEqualTo(JsonUtils.valueToTree(Map.of("taskSQL", shortSql)));
    assertThat(taskData.get(1))
        .isEqualTo(
            JsonUtils.valueToTree(
                Map.of("taskSQL", "b".repeat(30_000) + "...", "taskSQLTruncated", true)));
    assertThat(taskData.get(2))
        .isEqualTo(
            JsonUtils.valueToTree(
                Map.of("taskSQL", "b".repeat(5_000) + "...", "taskSQLTruncated", true)));
    assertThat(taskData.get(3))
        .isEqualTo(JsonUtils.valueToTree(Map.of("taskSQL", "...", "taskSQLTruncated", true)));
  }

  @Test
  void batchWithinBudgetKeepsTheOriginalSerializedShape() throws Exception {
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      List<String> references = dashboardReferences(entities, 4);
      List<Map<String, Object>> reads = new ArrayList<>();
      for (int i = 0; i < references.size(); i++) {
        reads.add(
            readDetails(
                Map.of("entityType", Entity.DASHBOARD_DATA_MODEL, "fqn", "dash.model" + i)));
      }
      Map<String, Object> original = new LinkedHashMap<>();
      original.put("entities", reads);
      original.put("requested", 4);
      original.put("returned", 4);

      assertThat(JsonUtils.pojoToJson(readDetails(Map.of("entities", references))))
          .isEqualTo(JsonUtils.pojoToJson(original));
    }
  }

  @Test
  void batchFitsExactlyAtTheCapAndTruncatesOneCharacterOver() throws Exception {
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      List<String> references = dashboardReferences(entities, 3);
      Map<String, Object> params = Map.of("entities", references);
      int padding =
          McpResponseTrim.MAX_RESPONSE_CHARS
              - McpResponseTrim.serializedLength(readDetails(params));
      stubRead(
          entities,
          Entity.DASHBOARD_DATA_MODEL,
          dashboardModel("dash.model2", "x".repeat(20_000 + padding)));
      Map<String, Object> full = readDetails(params);
      assertThat(McpResponseTrim.serializedLength(full))
          .isEqualTo(McpResponseTrim.MAX_RESPONSE_CHARS);
      assertThat(full).doesNotContainKey("truncated");

      stubRead(
          entities,
          Entity.DASHBOARD_DATA_MODEL,
          dashboardModel("dash.model2", "x".repeat(20_000 + padding + 1)));
      Map<String, Object> partial = readDetails(params);
      assertPartialBatch(partial, 3, 3, 1, McpResponseTrim.MAX_RESPONSE_CHARS);
      assertThat(batchSlot(partial, 0).path("fullyQualifiedName").asText())
          .isEqualTo("dash.model0");
      assertThat(batchSlot(partial, 1).path("fullyQualifiedName").asText())
          .isEqualTo("dash.model1");
      assertOmitted(partial, 2, references.get(2));
    }
  }

  @Test
  void sixModelsKeepTheFirstFourAndMarkTheOriginalPositions() throws Exception {
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      List<String> references = dashboardReferences(entities, 6);
      Map<String, Object> response = readDetails(Map.of("entities", references));

      assertPartialBatch(response, 6, 6, 2, 100_000);
      for (int i = 0; i < 4; i++) {
        assertThat(batchSlot(response, i).path("fullyQualifiedName").asText())
            .isEqualTo("dash.model" + i);
        assertThat(batchSlot(response, i).path("sql").asText()).isEqualTo("x".repeat(20_000));
      }
      assertOmitted(response, 4, references.get(4));
      assertOmitted(response, 5, references.get(5));
      assertThat(response.get("message").toString()).contains("[4, 5]", "separate call");
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void batchSkipsAForcedWideColumnAndKeepsLaterEntries(int wideIndex) throws Exception {
    Table wide =
        new Table()
            .withName("wide")
            .withFullyQualifiedName("svc.db.schema.wide")
            .withColumns(
                List.of(new Column().withName("wide_col").withDescription("x".repeat(110_000))));
    String wideRef = "table:svc.db.schema.wide";
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubRead(entities, Entity.TABLE, wide);
      List<String> references = new ArrayList<>(dashboardReferences(entities, 2));
      references.add(wideIndex, wideRef);
      references.add("malformed");

      Map<String, Object> single =
          readDetails(Map.of("entityType", Entity.TABLE, "fqn", wide.getFullyQualifiedName()));
      assertThat(single).containsEntry("oversizedColumnOffset", 0);
      assertThat(McpResponseTrim.serializedLength(single)).isGreaterThan(100_000);

      Map<String, Object> response = readDetails(Map.of("entities", references));
      assertPartialBatch(response, 4, 4, 1, 100_000);
      assertOmitted(response, wideIndex, wideRef);
      assertThat(batchSlot(response, wideIndex == 0 ? 1 : 0).path("fullyQualifiedName").asText())
          .isEqualTo("dash.model0");
      assertThat(batchSlot(response, 2).path("fullyQualifiedName").asText())
          .isEqualTo("dash.model1");
      assertThat(batchSlot(response, 3).path("requested").asText()).isEqualTo("malformed");
      assertThat(batchSlot(response, 3).path("error").asText())
          .contains("Expected 'entityType:fqn'");
      assertThat(response.get("message").toString()).contains("columnLimit", "include");
    }
  }

  @Test
  void batchMeasuresTheAddedContentSectionBeforeKeepingAnEntity() throws Exception {
    String fqn = "Knowledge.LongArticle";
    Page article =
        new Page()
            .withName("LongArticle")
            .withFullyQualifiedName(fqn)
            .withDescription("Read the manual. ".repeat(3_000).strip());
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubRead(entities, Entity.PAGE, article);
      DashboardDataModel model = dashboardModel("dash.small", "SELECT 1");
      stubRead(entities, Entity.DASHBOARD_DATA_MODEL, model);
      assertThat(
              McpResponseTrim.serializedLength(
                  readDetails(Map.of("entityType", Entity.PAGE, "fqn", fqn))))
          .isLessThan(100_000);
      Map<String, Object> included =
          readDetails(
              Map.of(
                  "entityType", Entity.PAGE, "fqn", fqn, "include", List.of("content", "quality")));
      assertThat(castMap(included.get("content")))
          .containsEntry("content", article.getDescription());
      assertThat(McpResponseTrim.serializedLength(included)).isGreaterThan(100_000);

      Map<String, Object> response =
          readDetails(
              Map.of(
                  "entities", List.of("page:" + fqn, "dashboardDataModel:dash.small"),
                  "include", List.of("content", "quality")));
      assertPartialBatch(response, 2, 2, 1, 100_000);
      assertOmitted(response, 0, "page:" + fqn);
      assertThat(batchSlot(response, 1).path("fullyQualifiedName").asText())
          .isEqualTo("dash.small");
    }
  }

  @Test
  void overflowingBatchKeepsErrorsAndCapsLongRequestedReferences() throws Exception {
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      DashboardDataModel model = dashboardModel("dash.small", "SELECT 1");
      stubRead(entities, Entity.DASHBOARD_DATA_MODEL, model);
      entities
          .when(
              () -> Entity.getEntityByName(Entity.DASHBOARD_DATA_MODEL, "dash.missing", "*", null))
          .thenThrow(EntityNotFoundException.byName("dash.missing"));
      String malformed = "x".repeat(101_000);
      Map<String, Object> response =
          readDetails(
              Map.of(
                  "entities",
                  List.of(
                      malformed,
                      "dashboardDataModel:dash.small",
                      "dashboardDataModel:dash.missing")));

      assertPartialBatch(response, 3, 3, 0, McpResponseTrim.MAX_RESPONSE_CHARS);
      assertThat(batchSlot(response, 0).path("requested").asText()).isEqualTo("x".repeat(200));
      assertThat(batchSlot(response, 0).path("error").asText())
          .contains("Expected 'entityType:fqn'");
      assertThat(batchSlot(response, 1).path("fullyQualifiedName").asText())
          .isEqualTo("dash.small");
      assertThat(batchSlot(response, 2).path("requested").asText())
          .isEqualTo("dashboardDataModel:dash.missing");
      assertThat(batchSlot(response, 2).path("error").asText())
          .isEqualTo("Entity with name [dash.missing] not found.");
    }
  }

  @ParameterizedTest
  @CsvSource({"3,3", "11,10"})
  void batchPreservesEveryOmittedSlotAndReportsTheReferenceLimit(int requested, int returned)
      throws Exception {
    DashboardDataModel huge =
        dashboardModel("dash.huge", "SELECT 1").withDescription("x".repeat(110_000));
    String reference = "dashboardDataModel:dash.huge";
    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      stubRead(entities, Entity.DASHBOARD_DATA_MODEL, huge);
      Map<String, Object> response =
          readDetails(Map.of("entities", java.util.Collections.nCopies(requested, reference)));

      assertPartialBatch(response, requested, returned, returned, 100_000);
      for (int i = 0; i < returned; i++) {
        assertOmitted(response, i, reference);
      }
      String message = response.get("message").toString();
      assertThat(message).contains("separate call", "columnLimit", "include");
      assertThat(message.contains("Ask for at most 10 per call.")).isEqualTo(requested > 10);
    }
  }

  private static void assertPartialBatch(
      Map<String, Object> response, int requested, int returned, int omitted, int cap) {
    assertThat(response)
        .containsEntry("requested", requested)
        .containsEntry("returned", returned)
        .containsEntry("omitted", omitted)
        .containsEntry("truncated", true);
    assertThat(JsonUtils.valueToTree(response).path("entities").size()).isEqualTo(returned);
    assertThat(McpResponseTrim.serializedLength(response)).isLessThanOrEqualTo(cap);
  }

  private static JsonNode batchSlot(Map<String, Object> response, int index) {
    return JsonUtils.valueToTree(response).path("entities").path(index);
  }

  private static void assertOmitted(Map<String, Object> response, int index, String requested) {
    assertThat(batchSlot(response, index))
        .isEqualTo(
            JsonUtils.valueToTree(Map.of("index", index, "requested", requested, "omitted", true)));
  }

  private static List<String> dashboardReferences(MockedStatic<Entity> entities, int count) {
    List<String> references = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      String fqn = "dash.model" + i;
      stubRead(entities, Entity.DASHBOARD_DATA_MODEL, dashboardModel(fqn, "x".repeat(20_000)));
      references.add("dashboardDataModel:" + fqn);
    }
    return references;
  }

  private static DashboardDataModel dashboardModel(String fqn, String sql) {
    return new DashboardDataModel()
        .withName(fqn.substring(fqn.lastIndexOf('.') + 1))
        .withFullyQualifiedName(fqn)
        .withSql(sql);
  }

  private static void stubRead(MockedStatic<Entity> entities, String type, EntityInterface entity) {
    entities
        .when(
            () ->
                Entity.getEntityByName(
                    eq(type), eq(entity.getFullyQualifiedName()), anyString(), any()))
        .thenReturn(entity);
  }

  private static Map<String, Object> readDetails(Map<String, Object> params) throws Exception {
    return new GetEntityTool().execute(mock(Authorizer.class), securityContextFor("alice"), params);
  }

  @Test
  void forcedOversizedColumnIsFlaggedWithOffsetAndSkipHint() {
    Map<String, Object> bigColumn = column("big_struct", "x");
    bigColumn.put("blob", "z".repeat((int) (McpResponseTrim.MAX_RESPONSE_CHARS * 0.85)));
    List<Map<String, Object>> columns = new ArrayList<>();
    columns.add(bigColumn);
    columns.add(column("normal", "y"));
    Map<String, Object> entity = new HashMap<>();
    entity.put("name", "wide_table");
    entity.put("columns", columns);

    Map<String, Object> firstPage = GetEntityTool.applyColumnWindow(entity, 0, -1);

    assertThat(firstPage.get("oversizedColumnOffset")).isEqualTo(0);
    assertThat(firstPage.get("returnedColumns")).isEqualTo(1);
    assertThat(firstPage.get("hasMoreColumns")).isEqualTo(Boolean.TRUE);
    assertThat((String) firstPage.get("columnsMessage"))
        .contains("very large")
        .contains("columnOffset=1");
  }

  @Test
  void normalSingleColumnPageIsNotFlaggedOversized() {
    Map<String, Object> entity = wideEntity(5, 10);

    Map<String, Object> page = GetEntityTool.applyColumnWindow(entity, 4, 1);

    assertThat(page.get("returnedColumns")).isEqualTo(1);
    assertThat(page).doesNotContainKey("oversizedColumnOffset");
    assertThat((String) page.get("columnsMessage")).doesNotContain("very large");
  }

  @Test
  void shortSchemaAndModelSqlAreUntouched() {
    Map<String, Object> dataModel = new HashMap<>();
    dataModel.put("sql", "SELECT 1");
    Map<String, Object> entity = new HashMap<>();
    entity.put("schemaDefinition", "CREATE TABLE t (id INT)");
    entity.put("dataModel", dataModel);

    Map<String, Object> cleaned = GetEntityTool.cleanEntityResponse(Entity.TABLE, entity);

    assertThat(cleaned.get("schemaDefinition")).isEqualTo("CREATE TABLE t (id INT)");
    assertThat(cleaned).doesNotContainKey("schemaDefinitionTruncated");
    assertThat(castMap(cleaned.get("dataModel"))).doesNotContainKey("sqlTruncated");
  }

  @Test
  void nullEntityYieldsEmptyResponse() {
    assertThat(GetEntityTool.cleanEntityResponse(Entity.TABLE, null)).isEmpty();
  }

  private static Map<String, Object> wideEntity(int columnCount, int descriptionChars) {
    List<Map<String, Object>> columns = new ArrayList<>();
    for (int i = 0; i < columnCount; i++) {
      columns.add(column("col_" + i, "d".repeat(descriptionChars)));
    }
    Map<String, Object> entity = new HashMap<>();
    entity.put("name", "wide_table");
    entity.put("fullyQualifiedName", "svc.db.schema.wide_table");
    entity.put("description", "table level description");
    entity.put("columns", columns);
    return entity;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> columnsOf(Map<String, Object> entity) {
    return (List<Object>) entity.get("columns");
  }

  @Test
  void smallEntityGetsNoWindowMarkers() {
    Map<String, Object> entity = wideEntity(3, 10);

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 0, -1);

    assertThat(columnsOf(windowed)).hasSize(3);
    assertThat(windowed)
        .doesNotContainKeys(
            "columnsTruncated",
            "totalColumns",
            "returnedColumns",
            "hasMoreColumns",
            "columnOffset");
  }

  @Test
  void explicitLimitAndOffsetPageColumnsWithMarkers() {
    Map<String, Object> entity = wideEntity(20, 10);

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 5, 4);

    List<Object> cols = columnsOf(windowed);
    assertThat(cols).hasSize(4);
    assertThat(castMap(cols.get(0)).get("name")).isEqualTo("col_5");
    assertThat(windowed.get("totalColumns")).isEqualTo(20);
    assertThat(windowed.get("returnedColumns")).isEqualTo(4);
    assertThat(windowed.get("columnOffset")).isEqualTo(5);
    assertThat(windowed.get("columnsTruncated")).isEqualTo(Boolean.TRUE);
    assertThat(windowed.get("hasMoreColumns")).isEqualTo(Boolean.TRUE);
  }

  @Test
  void lastPageReportsNoMoreColumns() {
    Map<String, Object> entity = wideEntity(10, 10);

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 8, 5);

    assertThat(columnsOf(windowed)).hasSize(2);
    assertThat(windowed.get("hasMoreColumns")).isEqualTo(Boolean.FALSE);
    assertThat(windowed.get("returnedColumns")).isEqualTo(2);
  }

  @Test
  void oversizedColumnsAreAutoCappedUnderBudgetKeepingMetadata() {
    Map<String, Object> entity = wideEntity(2_000, 400);

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 0, -1);

    List<Object> cols = columnsOf(windowed);
    assertThat(cols).isNotEmpty().hasSizeLessThan(2_000);
    assertThat(windowed.get("columnsTruncated")).isEqualTo(Boolean.TRUE);
    assertThat(windowed.get("totalColumns")).isEqualTo(2_000);
    assertThat(windowed.get("hasMoreColumns")).isEqualTo(Boolean.TRUE);
    assertThat(windowed.get("name")).isEqualTo("wide_table");
    assertThat(windowed.get("description")).isEqualTo("table level description");
    assertThat(JsonUtils.pojoToJson(windowed).length())
        .isLessThan(McpResponseTrim.MAX_RESPONSE_CHARS);
  }

  @Test
  void explicitZeroColumnLimitReturnsNoColumnsAndStopsPaging() {
    Map<String, Object> entity = wideEntity(20, 10);

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 0, 0);

    assertThat(columnsOf(windowed)).isEmpty();
    assertThat(windowed.get("returnedColumns")).isEqualTo(0);
    assertThat(windowed.get("hasMoreColumns")).isEqualTo(Boolean.FALSE);
  }

  @Test
  void entityOverheadExceedingBudgetReturnsNoColumnsAndStopsPaging() {
    Map<String, Object> entity = new HashMap<>();
    entity.put("name", "huge_meta_table");
    entity.put("description", "z".repeat((int) (McpResponseTrim.MAX_RESPONSE_CHARS * 0.85)));
    entity.put("columns", new ArrayList<>(List.of(column("a", "x"), column("b", "y"))));

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 0, -1);

    assertThat(columnsOf(windowed)).isEmpty();
    assertThat(windowed.get("returnedColumns")).isEqualTo(0);
    assertThat(windowed.get("hasMoreColumns")).isEqualTo(Boolean.FALSE);
  }

  @Test
  void singleColumnLargerThanBudgetStillAdvancesPaging() {
    Map<String, Object> bigColumn = column("big_struct", "x");
    bigColumn.put("blob", "z".repeat((int) (McpResponseTrim.MAX_RESPONSE_CHARS * 0.85)));
    List<Map<String, Object>> columns = new ArrayList<>();
    columns.add(bigColumn);
    columns.add(column("normal", "y"));
    Map<String, Object> entity = new HashMap<>();
    entity.put("name", "wide_table");
    entity.put("columns", columns);

    Map<String, Object> firstPage = GetEntityTool.applyColumnWindow(entity, 0, -1);

    assertThat(columnsOf(firstPage)).hasSize(1);
    assertThat(castMap(columnsOf(firstPage).get(0)).get("name")).isEqualTo("big_struct");
    assertThat(firstPage.get("returnedColumns")).isEqualTo(1);
    assertThat(firstPage.get("hasMoreColumns")).isEqualTo(Boolean.TRUE);
  }

  @Test
  void nonTableEntityWithoutColumnsPassesThrough() {
    Map<String, Object> entity = new HashMap<>();
    entity.put("name", "my_dashboard");
    entity.put("description", "dash");

    Map<String, Object> windowed = GetEntityTool.applyColumnWindow(entity, 0, 50);

    assertThat(windowed).isEqualTo(entity).doesNotContainKey("columnsTruncated");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }

  @Test
  void parseReferenceSplitsOnTheFirstColonOnly() {
    // A testCase FQN embeds colons; splitting on all of them would truncate a valid entity.
    GetEntityTool.EntityRef parsed =
        GetEntityTool.parseReference("testCase:svc.db.schema.tbl.col::column_values_between");

    assertEquals("testCase", parsed.entityType());
    assertEquals("svc.db.schema.tbl.col::column_values_between", parsed.fqn());
  }

  @Test
  void parseReferenceTrimsAndAcceptsTheOrdinaryForm() {
    GetEntityTool.EntityRef parsed =
        GetEntityTool.parseReference("  table : sample_data.ecommerce_db.shopify.dim_address ");

    assertEquals("table", parsed.entityType());
    assertEquals("sample_data.ecommerce_db.shopify.dim_address", parsed.fqn());
  }

  @Test
  void parseReferenceRejectsWhatCannotBeAnEntity() {
    assertNull(GetEntityTool.parseReference(null));
    assertNull(GetEntityTool.parseReference("no-colon-at-all"), "a bare FQN has no entity type");
    assertNull(GetEntityTool.parseReference(":svc.db.tbl"), "an empty type is not resolvable");
    assertNull(GetEntityTool.parseReference("table:"), "an empty FQN is not resolvable");
  }
}
