package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.RelationshipTypeTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.mcp.AiSkillResource;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreateDashboardDataModel.DashboardServiceType;
import org.openmetadata.schema.api.services.CreateDashboardService;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;

public class McpIntegrationIT extends McpTestBase {

  private static final String SEARCH_METADATA = "search_metadata";
  private static Table testTable;

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
    testTable = createServiceDatabaseSchemaTable("mcp_it");
  }

  @Test
  void testMcpInitialization() throws Exception {
    Map<String, Object> initRequest = McpTestUtils.createInitializeRequest();
    JsonNode responseJson = executeMcpRequest(initRequest);

    assertThat(responseJson.has("jsonrpc")).isTrue();
    assertThat(responseJson.get("jsonrpc").asText()).isEqualTo("2.0");
    assertThat(responseJson.has("result")).isTrue();

    JsonNode result = responseJson.get("result");
    assertThat(result.has("protocolVersion")).isTrue();
    assertThat(result.has("capabilities")).isTrue();
    assertThat(result.has("serverInfo")).isTrue();
  }

  @Test
  void testMcpToolsList() throws Exception {
    Map<String, Object> toolsListRequest = new HashMap<>();
    toolsListRequest.put("jsonrpc", "2.0");
    toolsListRequest.put("id", UUID.randomUUID().toString());
    toolsListRequest.put("method", "tools/list");

    JsonNode responseJson = executeMcpRequest(toolsListRequest);
    assertThat(responseJson.has("result")).isTrue();

    JsonNode result = responseJson.get("result");
    assertThat(result.has("tools")).isTrue();
    assertThat(result.get("tools").isArray()).isTrue();
    assertThat(result.get("tools").size()).isGreaterThan(0);

    boolean hasSearchTool = false;
    boolean hasGetEntityTool = false;
    for (JsonNode tool : result.get("tools")) {
      String toolName = tool.get("name").asText();
      if ("search_metadata".equals(toolName)) {
        hasSearchTool = true;
      } else if ("get_entity_details".equals(toolName)) {
        hasGetEntityTool = true;
      }
    }
    assertThat(hasSearchTool).isTrue();
    assertThat(hasGetEntityTool).isTrue();
  }

  @Test
  void searchMetadataExampleCanBeCalledUnchanged() throws Exception {
    JsonNode list = executeMcpRequest(McpTestUtils.createJsonRpcRequest("tools/list", Map.of()));
    JsonNode search =
        StreamSupport.stream(list.at("/result/tools").spliterator(), false)
            .filter(tool -> "search_metadata".equals(tool.path("name").asText()))
            .findFirst()
            .orElseThrow();
    JsonNode examples = search.at("/inputSchema/examples");
    assertThat(examples.isArray()).isTrue();
    assertThat(examples.size()).isEqualTo(1);
    Map<String, Object> arguments =
        OBJECT_MAPPER.convertValue(examples.get(0), new TypeReference<>() {});
    JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest("search_metadata", arguments));
    assertThat(response.has("error")).isFalse();
    assertThat(response.at("/result/isError").asBoolean(true)).isFalse();
    assertThat(response.at("/result/structuredContent/results").isArray()).isTrue();
  }

  @Test
  void discoverRelationshipTypeAndReadItsDefinition() throws Exception {
    final String name = "mcpRelation" + UUID.randomUUID().toString().replace("-", "");
    final RelationshipType type = RelationshipTypeTestSupport.createType(name, null);
    try {
      final JsonNode hit = awaitRelationshipType(name);
      final String predicate = type.getRdfPredicate().toString();
      assertThat(hit.path("rdfPredicate").asText()).isEqualTo(predicate);
      final JsonNode details =
          executeMcpRequest(
              McpTestUtils.createGetEntityToolCall(
                  hit.path("entityType").asText(), hit.path("fullyQualifiedName").asText()));
      assertThat(details.at("/result/structuredContent/rdfPredicate").asText())
          .isEqualTo(predicate);
    } finally {
      delete("relationshipTypes/" + type.getId());
    }
  }

  private JsonNode awaitRelationshipType(final String name) {
    final Map<String, Object> search =
        McpTestUtils.createToolCallRequest(
            SEARCH_METADATA,
            Map.of(
                "entityType", Entity.RELATIONSHIP_TYPE, "query", name, "fields", "rdfPredicate"));
    return Awaitility.await("relationship type indexed")
        .atMost(30, TimeUnit.SECONDS)
        .until(
            () -> executeMcpRequest(search).at("/result/structuredContent/results/0"),
            node -> name.equals(node.path("fullyQualifiedName").asText()));
  }

  @Test
  void testMcpPromptsList() throws Exception {
    Map<String, Object> promptsListRequest = new HashMap<>();
    promptsListRequest.put("jsonrpc", "2.0");
    promptsListRequest.put("id", UUID.randomUUID().toString());
    promptsListRequest.put("method", "prompts/list");

    JsonNode responseJson = executeMcpRequest(promptsListRequest);
    assertThat(responseJson.has("result")).isTrue();

    JsonNode result = responseJson.get("result");
    assertThat(result.has("prompts")).isTrue();
    assertThat(result.get("prompts").isArray()).isTrue();
  }

  @Test
  void testMcpPromptsGet() throws Exception {
    Map<String, Object> promptGetRequest =
        McpTestUtils.createPromptGetRequest("search_metadata", Map.of("query", "customer"));

    JsonNode responseJson = executeMcpRequest(promptGetRequest);
    assertThat(responseJson.has("error")).isFalse();
    assertThat(responseJson.at("/result/messages/0/content/text").asText()).contains("customer");
  }

  @Test
  void testGetEntityDetailsSurfacesCustomProperties() throws Exception {
    String propertyName = "mcpCustomProperty";
    String propertyValue = "mcp-value-" + UUID.randomUUID().toString().substring(0, 8);
    addStringCustomProperty(Entity.TABLE, propertyName);

    String jsonPatch =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/extension\",\"value\":{\"%s\":\"%s\"}}]",
            propertyName, propertyValue);
    patch("tables/" + testTable.getId(), jsonPatch);

    Map<String, Object> toolCallRequest =
        McpTestUtils.createGetEntityToolCall(Entity.TABLE, testTable.getFullyQualifiedName());
    JsonNode responseJson = executeMcpRequest(toolCallRequest);

    String responseText = responseJson.get("result").get("content").get(0).get("text").asText();
    assertThat(responseText).contains("extension");
    assertThat(responseText).contains(propertyValue);
  }

  @Test
  void testGetEntityDetailsFitsLookMlBatchAndCapsLargeModelSql() throws Exception {
    String serviceName = "mcp_lookml_" + UUID.randomUUID().toString().substring(0, 8);
    DashboardService service =
        post(
            "services/dashboardServices",
            new CreateDashboardService()
                .withName(serviceName)
                .withServiceType(DashboardServiceType.Looker),
            DashboardService.class);
    String sql = "view: orders {} ".repeat(1_250);
    String largeSql = "view: orders {} ".repeat(9_375);
    List<DashboardDataModel> models = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      models.add(
          post(
              "dashboard/datamodels",
              new CreateDashboardDataModel()
                  .withName("model_" + i)
                  .withService(service.getFullyQualifiedName())
                  .withDataModelType(DataModelType.LookMlView)
                  .withColumns(
                      List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))
                  .withSql(i == 6 ? largeSql : sql),
              DashboardDataModel.class));
    }
    List<String> references =
        models.stream()
            .map(model -> Entity.DASHBOARD_DATA_MODEL + ":" + model.getFullyQualifiedName())
            .toList();

    Map<String, Object> batch =
        McpTestUtils.createToolCallRequest(
            "get_entity_details", Map.of("entities", references.subList(0, 6)));
    JsonNode partial = readSuccessfulEntityDetails(batch);
    assertThat(partial.path("truncated").asBoolean()).isTrue();
    assertThat(partial.path("requested").asInt()).isEqualTo(6);
    assertThat(partial.path("returned").asInt()).isEqualTo(6);
    assertThat(partial.path("omitted").asInt()).isEqualTo(2);
    JsonNode slots = partial.path("entities");
    assertThat(slots.size()).isEqualTo(6);
    for (int i = 0; i < 4; i++) {
      JsonNode model = slots.get(i);
      assertThat(model.path("fullyQualifiedName").asText())
          .isEqualTo(models.get(i).getFullyQualifiedName());
      assertThat(model.path("sql").asText()).isEqualTo(sql);
      assertThat(model.has("sqlTruncated")).isFalse();
    }
    for (int i = 4; i < 6; i++) {
      assertThat(slots.get(i))
          .isEqualTo(
              OBJECT_MAPPER.valueToTree(
                  Map.of("index", i, "requested", references.get(i), "omitted", true)));
    }

    String largeFqn = models.getLast().getFullyQualifiedName();
    JsonNode large =
        readSuccessfulEntityDetails(
            McpTestUtils.createGetEntityToolCall(Entity.DASHBOARD_DATA_MODEL, largeFqn));
    assertThat(large.path("fullyQualifiedName").asText()).isEqualTo(largeFqn);
    assertThat(large.path("sql").asText()).isEqualTo(largeSql.substring(0, 60_000) + "...");
    assertThat(large.path("sqlTruncated").asBoolean()).isTrue();
  }

  private JsonNode readSuccessfulEntityDetails(Map<String, Object> request) throws Exception {
    JsonNode response = executeMcpRequest(request);
    assertThat(response.has("error")).isFalse();
    JsonNode result = response.path("result");
    assertThat(result.path("isError").isBoolean()).isTrue();
    assertThat(result.path("isError").asBoolean()).isFalse();
    JsonNode structured = result.path("structuredContent");
    assertThat(structured.isObject()).isTrue();
    assertThat(OBJECT_MAPPER.readTree(result.at("/content/0/text").asText())).isEqualTo(structured);
    return structured;
  }

  @Test
  void testGetEntityDetailsMasksServiceConnectionPassword() throws Exception {
    Map<String, Object> toolCallRequest =
        McpTestUtils.createGetEntityToolCall(
            Entity.DATABASE_SERVICE, testTable.getService().getFullyQualifiedName());
    JsonNode responseJson = executeMcpRequest(toolCallRequest);

    String responseText = responseJson.get("result").get("content").get(0).get("text").asText();
    JsonNode config = OBJECT_MAPPER.readTree(responseText).at("/connection/config");
    assertThat(config.at("/authType/password").asText())
        .isEqualTo(PasswordEntityMasker.PASSWORD_MASK);
    assertThat(config.at("/hostPort").asText()).isEqualTo("localhost:3306");
  }

  @Test
  void testPatchEntityOnServiceSavesTheDescriptionAndLeavesTheConnection() throws Exception {
    String serviceFqn = testTable.getService().getFullyQualifiedName();
    String description = "patched through MCP " + UUID.randomUUID().toString().substring(0, 8);

    JsonNode patched =
        executeMcpRequest(
            McpTestUtils.createPatchEntityToolCall(
                Entity.DATABASE_SERVICE,
                serviceFqn,
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\""
                    + description
                    + "\"}]"));
    JsonNode refused =
        executeMcpRequest(
            McpTestUtils.createPatchEntityToolCall(
                Entity.DATABASE_SERVICE,
                serviceFqn,
                "[{\"op\":\"replace\",\"path\":\"/connection/config/hostPort\","
                    + "\"value\":\"example.invalid:3306\"}]"));

    assertThat(patched.path("result").path("isError").asBoolean(false)).isFalse();
    assertThat(refused.path("result").path("isError").asBoolean(false)).isTrue();
    JsonNode stored = get("services/databaseServices/name/" + serviceFqn, JsonNode.class);
    assertThat(stored.path("description").asText()).isEqualTo(description);
    assertThat(stored.at("/connection/config/hostPort").asText()).isEqualTo("localhost:3306");
  }

  private static void addStringCustomProperty(String entityType, String propertyName)
      throws Exception {
    JsonNode entityTypeNode =
        get("metadata/types/name/" + entityType + "?category=Field", JsonNode.class);
    JsonNode stringTypeNode = get("metadata/types/name/string", JsonNode.class);

    Map<String, Object> propertyType = new HashMap<>();
    propertyType.put("id", stringTypeNode.get("id").asText());
    propertyType.put("type", "type");

    Map<String, Object> customProperty = new HashMap<>();
    customProperty.put("name", propertyName);
    customProperty.put("description", "MCP custom property test");
    customProperty.put("propertyType", propertyType);

    put("metadata/types/" + entityTypeNode.get("id").asText(), customProperty, JsonNode.class);
  }

  @Test
  void testMcpToolCall() throws Exception {
    Map<String, Object> toolCallRequest =
        McpTestUtils.createSearchMetadataToolCall("test", 5, Entity.TABLE);

    JsonNode responseJson = executeMcpRequest(toolCallRequest);
    assertThat(responseJson.has("result")).isTrue();

    JsonNode result = responseJson.get("result");
    assertThat(result.has("content")).isTrue();
    assertThat(result.get("content").isArray()).isTrue();

    JsonNode content = result.get("content");
    assertThat(content.size()).isGreaterThanOrEqualTo(1);
    assertThat(content.get(0).has("type")).isTrue();
    assertThat(content.get(0).get("type").asText()).isEqualTo("text");
  }

  @Test
  @Tag("load")
  @Disabled("Load test - run manually")
  void testConcurrentToolCalls() throws Exception {
    int numberOfCalls = 100;
    CountDownLatch startLatch = new CountDownLatch(1);
    CountDownLatch completionLatch = new CountDownLatch(numberOfCalls);
    AtomicReference<Exception> firstError = new AtomicReference<>();

    for (int i = 0; i < numberOfCalls; i++) {
      final int callId = i;
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  startLatch.await();

                  Map<String, Object> toolCallRequest =
                      McpTestUtils.createSearchMetadataToolCall("test" + callId, 5, Entity.TABLE);
                  String requestBody = OBJECT_MAPPER.writeValueAsString(toolCallRequest);

                  HttpRequest request =
                      HttpRequest.newBuilder()
                          .uri(URI.create(getMcpUrl("/mcp")))
                          .header("Content-Type", "application/json")
                          .header("Accept", "application/json, text/event-stream")
                          .header("Authorization", authToken)
                          .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                          .timeout(java.time.Duration.ofSeconds(30))
                          .build();

                  HttpResponse<String> response =
                      HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                  if (response.statusCode() == 503) {
                    // Server limit reached, acceptable
                  } else if (response.statusCode() == 200) {
                    String jsonContent = extractJsonFromResponse(response.body());
                    JsonNode responseJson = OBJECT_MAPPER.readTree(jsonContent);
                    if (!responseJson.has("result")) {
                      throw new RuntimeException("Missing result in tool call response " + callId);
                    }
                  } else {
                    throw new RuntimeException(
                        "Unexpected response code "
                            + response.statusCode()
                            + " for tool call "
                            + callId);
                  }
                } catch (Exception e) {
                  firstError.compareAndSet(null, e);
                } finally {
                  completionLatch.countDown();
                }
              });
    }

    startLatch.countDown();
    boolean allCompleted = completionLatch.await(30, TimeUnit.SECONDS);
    assertThat(allCompleted).isTrue();

    if (firstError.get() != null) {
      String errorMessage = firstError.get().getMessage();
      boolean isExpectedError =
          errorMessage.contains("503")
              || errorMessage.contains("Service unavailable")
              || errorMessage.contains("timeout");
      assertThat(isExpectedError).isTrue();
    }
  }

  @Test
  @Tag("load")
  @Disabled("Load test - run manually")
  void testComprehensiveMcpToolsLoadTest() throws Exception {
    int totalRequests = 10000;
    int concurrentConnections = 500;
    int requestsPerConnection = totalRequests / concurrentConnections;

    CountDownLatch startLatch = new CountDownLatch(1);
    CountDownLatch completionLatch = new CountDownLatch(concurrentConnections);

    AtomicReference<Exception> firstError = new AtomicReference<>();
    AtomicInteger successfulRequests = new AtomicInteger();
    AtomicInteger failedRequests = new AtomicInteger();

    for (int connectionId = 0; connectionId < concurrentConnections; connectionId++) {
      final int connId = connectionId;
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  startLatch.await();
                  for (int reqNum = 0; reqNum < requestsPerConnection; reqNum++) {
                    try {
                      Map<String, Object> toolCallRequest;
                      int toolIndex = (connId * requestsPerConnection + reqNum) % 3;
                      switch (toolIndex) {
                        case 0:
                          toolCallRequest =
                              McpTestUtils.createSearchMetadataToolCall("mcp_it", 3, Entity.TABLE);
                          break;
                        case 1:
                          toolCallRequest =
                              McpTestUtils.createGetEntityToolCall(
                                  "table", testTable.getFullyQualifiedName());
                          break;
                        default:
                          toolCallRequest =
                              McpTestUtils.createGetLineageToolCall(
                                  "table", testTable.getFullyQualifiedName(), 2, 2);
                          break;
                      }

                      String requestBody = OBJECT_MAPPER.writeValueAsString(toolCallRequest);
                      HttpRequest request =
                          HttpRequest.newBuilder()
                              .uri(URI.create(getMcpUrl("/mcp")))
                              .header("Content-Type", "application/json")
                              .header("Accept", "application/json, text/event-stream")
                              .header("Authorization", authToken)
                              .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                              .timeout(java.time.Duration.ofSeconds(60))
                              .build();

                      HttpResponse<String> response =
                          HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                      if (response.statusCode() == 200) {
                        successfulRequests.incrementAndGet();
                      } else {
                        failedRequests.incrementAndGet();
                      }
                      Thread.sleep(10);
                    } catch (Exception e) {
                      failedRequests.incrementAndGet();
                      firstError.compareAndSet(null, e);
                    }
                  }
                } catch (Exception e) {
                  failedRequests.addAndGet(requestsPerConnection);
                  firstError.compareAndSet(null, e);
                } finally {
                  completionLatch.countDown();
                }
              });
    }

    startLatch.countDown();
    boolean allCompleted = completionLatch.await(10, TimeUnit.MINUTES);

    assertThat(allCompleted).isTrue();
    assertThat(successfulRequests.get()).isGreaterThan(totalRequests / 2);
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void skillSearchAdvertisesOnlyPublishedPackages(TestNamespace ns) throws Exception {
    AISkill skill = createSkill(ns, List.of());
    String fqn = skill.getFullyQualifiedName();
    var search =
        McpTestUtils.createToolCallRequest(
            "search_metadata",
            Map.of(
                "entityType",
                Entity.AI_SKILL,
                "queryFilter",
                Map.of("term", Map.of("fullyQualifiedName", fqn))));
    JsonNode draftHit =
        Awaitility.await("working skill is indexed")
            .atMost(Duration.ofSeconds(60))
            .until(
                () -> executeMcpRequest(search).at("/result/structuredContent/results/0"),
                hit -> fqn.equals(hit.path("fullyQualifiedName").asText()));
    assertThat(draftHit.has("instructionsUri")).isFalse();
    assertThat(draftHit.has("manifestUri")).isFalse();

    approveSkill(skill);
    patch(
        "aiSkills/" + skill.getId(),
        OBJECT_MAPPER.writeValueAsString(
            List.of(Map.of("op", "replace", "path", "/instructions", "value", "New draft"))));
    assertThat(get("aiSkills/" + skill.getId(), AISkill.class).getEntityStatus())
        .isEqualTo(EntityStatus.DRAFT);
    JsonNode publishedHit = executeMcpRequest(search).at("/result/structuredContent/results/0");
    assertThat(publishedHit.required("instructionsUri").asText())
        .isEqualTo(AiSkillResource.INSTRUCTIONS.uriFor(fqn));
    assertThat(publishedHit.required("manifestUri").asText())
        .isEqualTo(AiSkillResource.MANIFEST.uriFor(fqn, 0));
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void skillSearchReturnsAReadableAddressWithoutInstructions(TestNamespace ns) throws Exception {
    List<AISkillFile> files = largeSupportingFiles();
    AISkill skill = createSkill(ns, files);
    assertThat(skill.getEntityStatus()).isEqualTo(EntityStatus.DRAFT);
    String fqn = skill.getFullyQualifiedName();
    for (String uri :
        List.of(
            AiSkillResource.INSTRUCTIONS.uriFor(fqn),
            AiSkillResource.MANIFEST.uriFor(fqn, 0),
            AiSkillResource.FILE.uriFor(fqn, files.getFirst().getPath()))) {
      assertThat(
              executeMcpRequest(
                      McpTestUtils.createJsonRpcRequest("resources/read", Map.of("uri", uri)))
                  .at("/error/code")
                  .asInt())
          .isEqualTo(-32002);
    }
    assertThat(getResponse(publishedPath(skill), authToken).statusCode()).isEqualTo(404);
    approveSkill(skill);
    var transport =
        HttpClientStreamableHttpTransport.builder(TestSuiteBootstrap.getBaseUrl())
            .endpoint("/mcp")
            .openConnectionOnStartup(false)
            .requestBuilder(HttpRequest.newBuilder().header("Authorization", authToken))
            .build();
    try (var client = McpClient.sync(transport).build()) {
      assertThat(client.initialize().capabilities().resources()).isNotNull();
      var search =
          new McpSchema.CallToolRequest(
              "search_metadata",
              Map.of(
                  "queryFilter",
                  Map.of("term", Map.of("fullyQualifiedName", fqn)),
                  "entityType",
                  Entity.AI_SKILL,
                  "fields",
                  "instructions,files"));
      JsonNode hit =
          Awaitility.await("registered skill is indexed")
              .atMost(Duration.ofSeconds(60))
              .until(
                  () ->
                      OBJECT_MAPPER
                          .valueToTree(client.callTool(search).structuredContent())
                          .at("/results/0"),
                  node -> fqn.equals(node.path("fullyQualifiedName").asText()));
      assertThat(hit.has("instructions")).isFalse();
      assertThat(hit.has("files")).isFalse();
      String uri = hit.required("instructionsUri").asText();
      assertThat(client.readResource(new McpSchema.ReadResourceRequest(uri)).contents())
          .singleElement()
          .isInstanceOfSatisfying(
              McpSchema.TextResourceContents.class,
              body -> {
                assertThat(body.mimeType()).isEqualTo("text/markdown");
                assertThat(body.text()).isEqualTo(skill.getInstructions());
              });
      assertSkillPackage(
          client, hit.required("manifestUri").asText(), skill.getInstructions(), files);
      var file = files.getFirst();
      var fileDetails =
          client.callTool(
              new McpSchema.CallToolRequest(
                  "get_entity_details",
                  Map.of(
                      "entityType",
                      Entity.AI_SKILL,
                      "fqn",
                      fqn,
                      "include",
                      List.of("skillPackage"),
                      "skillFilePath",
                      file.getPath())));
      assertThat(
              OBJECT_MAPPER.valueToTree(fileDetails.structuredContent()).required("text").asText())
          .isEqualTo(file.getContent());
      var details =
          client.callTool(
              new McpSchema.CallToolRequest(
                  "get_entity_details",
                  Map.of(
                      "entityType", Entity.AI_SKILL, "fqn", fqn, "include", List.of("content"))));
      assertThat(
              OBJECT_MAPPER
                  .valueToTree(details.structuredContent())
                  .at("/content/content")
                  .asText())
          .isEqualTo(skill.getInstructions());
    }
  }

  private static void assertSkillPackage(
      McpSyncClient client, String firstPage, String instructions, List<AISkillFile> expected)
      throws Exception {
    List<String> paths = new ArrayList<>();
    String uri = firstPage;
    do {
      var manifest = readSkillResource(client, uri, "application/json");
      assertThat(manifest).doesNotContain("x".repeat(100));
      JsonNode page = OBJECT_MAPPER.readTree(manifest);
      assertThat(
              readSkillResource(client, page.required("instructionsUri").asText(), "text/markdown"))
          .isEqualTo(instructions);
      assertThat(page.required("files").size()).isBetween(1, 4);
      for (var entry : page.required("files")) {
        var file = expected.get(paths.size());
        paths.add(entry.required("path").asText());
        assertThat(entry.required("kind").asText()).isEqualTo(file.getKind());
        if (file.getContent() == null) {
          assertThat(entry.hasNonNull("uri")).isFalse();
          assertThat(entry.hasNonNull("sizeBytes")).isFalse();
        } else {
          assertThat(entry.required("sizeBytes").asInt())
              .isEqualTo(file.getContent().getBytes(StandardCharsets.UTF_8).length);
          assertThat(readSkillResource(client, entry.required("uri").asText(), "text/plain"))
              .isEqualTo(file.getContent());
        }
      }
      uri = page.path("nextUri").textValue();
    } while (uri != null && paths.size() <= expected.size());
    assertThat(paths)
        .containsExactlyElementsOf(expected.stream().map(AISkillFile::getPath).toList());
    assertThat(uri).isNull();
  }

  private static String readSkillResource(McpSyncClient client, String uri, String mimeType) {
    var contents = client.readResource(new McpSchema.ReadResourceRequest(uri)).contents();
    assertThat(contents).singleElement().isInstanceOf(McpSchema.TextResourceContents.class);
    var file = (McpSchema.TextResourceContents) contents.getFirst();
    assertThat(file.uri()).isEqualTo(uri);
    assertThat(file.mimeType()).isEqualTo(mimeType);
    return file.text();
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void skillInstructionsRespectEntityAccessAndDeletion(TestNamespace ns) throws Exception {
    String suffix = ns.uniqueShortId();
    String tag = createRestrictedTag(suffix);
    List<AISkillFile> files = largeSupportingFiles();
    AISkill skill = createSkill(ns, files);
    approveSkill(skill);
    String fqn = skill.getFullyQualifiedName();
    String reader =
        createUserDeniedByCondition(
            suffix, "matchAnyTag('%s')".formatted(tag), List.of(Entity.AI_SKILL));
    var resource = instructionsResource(fqn);
    var details =
        McpTestUtils.createToolCallRequest(
            "get_entity_details",
            Map.of("entityType", Entity.AI_SKILL, "fqn", fqn, "include", List.of("content")));
    assertThat(executeMcpRequest(resource, reader).at("/result/contents/0/text").asText())
        .isEqualTo(skill.getInstructions());
    assertThat(
            executeMcpRequest(details, reader)
                .at("/result/structuredContent/content/content")
                .asText())
        .isEqualTo(skill.getInstructions());

    var manifest =
        McpTestUtils.createJsonRpcRequest(
            "resources/read", Map.of("uri", AiSkillResource.MANIFEST.uriFor(fqn, 0)));
    var page =
        OBJECT_MAPPER.readTree(
            executeMcpRequest(manifest, reader).at("/result/contents/0/text").asText());
    var file =
        McpTestUtils.createJsonRpcRequest(
            "resources/read", Map.of("uri", page.at("/files/0/uri").asText()));
    assertThat(executeMcpRequest(file, reader).at("/result/contents/0/text").asText())
        .isEqualTo(files.getFirst().getContent());
    for (String path : List.of("unknown.md", "source-only.txt")) {
      var absent =
          McpTestUtils.createJsonRpcRequest(
              "resources/read", Map.of("uri", AiSkillResource.FILE.uriFor(fqn, path)));
      assertThat(executeMcpRequest(absent, reader).at("/error/code").asInt()).isEqualTo(-32002);
    }
    String path = "aiSkills/" + skill.getId();
    var label = new TagLabel().withTagFQN(tag).withSource(TagLabel.TagSource.CLASSIFICATION);
    patch(
        path,
        OBJECT_MAPPER.writeValueAsString(
            List.of(Map.of("op", "add", "path", "/tags", "value", List.of(label)))));
    assertThat(getResponse(publishedPath(skill), reader).statusCode()).isEqualTo(403);
    var deniedDetails = executeMcpRequest(details, reader);
    assertThat(deniedDetails.at("/result/structuredContent/statusCode").asInt()).isEqualTo(403);
    assertThat(deniedDetails.at("/result/structuredContent").has("content")).isFalse();
    for (var read : List.of(resource, manifest, file)) {
      var deniedResource = executeMcpRequest(read, reader);
      assertThat(deniedResource.at("/error/code").asInt()).isEqualTo(-32002);
      assertThat(deniedResource.has("result")).isFalse();
    }

    assertThat(deleteResponse(path).statusCode()).isBetween(200, 204);
    assertThat(getResponse(publishedPath(skill), authToken).statusCode()).isEqualTo(404);
    for (var read : List.of(resource, manifest, file)) {
      assertThat(executeMcpRequest(read).at("/error/code").asInt()).isEqualTo(-32002);
    }
    assertThat(putResponse("aiSkills/restore", Map.of("id", skill.getId()), authToken).statusCode())
        .isEqualTo(200);
    assertThat(getResponse(publishedPath(skill), authToken).statusCode()).isEqualTo(404);
  }

  private static Map<String, Object> instructionsResource(String fqn) {
    return McpTestUtils.createJsonRpcRequest(
        "resources/read", Map.of("uri", AiSkillResource.INSTRUCTIONS.uriFor(fqn)));
  }

  private static String publishedPath(AISkill skill) {
    return "aiSkills/" + skill.getId() + "/published";
  }

  private static AISkill submitSkill(AISkill skill) throws Exception {
    return post(
        "aiGovernance/aiSkill/" + skill.getId() + "/submitForReview", Map.of(), AISkill.class);
  }

  private static Task awaitReviewTask(AISkill submitted) {
    return Awaitility.await("assigned registry review for " + submitted.getId())
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                SdkClients.user3Client()
                    .tasks()
                    .listAssigned(TaskEntityStatus.Open, null, null, "about", 1000)
                    .getData()
                    .stream()
                    .filter(
                        task ->
                            task.getAbout() != null
                                && submitted.getId().equals(task.getAbout().getId()))
                    .filter(task -> reviewsSubmittedVersion(task, submitted.getVersion()))
                    .findFirst()
                    .orElse(null),
            Objects::nonNull);
  }

  private static boolean reviewsSubmittedVersion(Task task, Double submittedVersion) {
    // A delayed creation or edit event can open a task before the submission event is processed.
    return task.getWorkflowInstanceId() != null
        && WorkflowHandler.getInstance()
                .getRuntimeService()
                .createProcessInstanceQuery()
                .processInstanceBusinessKey(task.getWorkflowInstanceId().toString())
                .variableValueEquals(
                    getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE),
                    submittedVersion)
                .count()
            > 0;
  }

  private static void approveSkill(AISkill skill) throws Exception {
    final AISkill submitted = submitSkill(skill);
    resolveSkill(awaitReviewTask(submitted), true);
    final String path = publishedPath(submitted);
    Awaitility.await("approved package " + submitted.getId())
        .atMost(Duration.ofMinutes(1))
        .untilAsserted(
            () -> {
              var response = getResponse(path, authToken);
              if (response.statusCode() != 200 && response.statusCode() != 404) {
                throw new IllegalStateException(
                    "GET %s returned %d: %s"
                        .formatted(path, response.statusCode(), response.body()));
              }
              assertThat(response.statusCode())
                  .as("publication of version %s", submitted.getVersion())
                  .isEqualTo(200);
              AISkill published = OBJECT_MAPPER.readValue(response.body(), AISkill.class);
              assertThat(published.getVersion()).isEqualTo(submitted.getVersion());
              assertThat(published.getInstructions()).isEqualTo(submitted.getInstructions());
            });
  }

  private static ResolveTask decision(boolean approve) {
    return new ResolveTask()
        .withTransitionId(approve ? "approve" : "reject")
        .withResolutionType(approve ? TaskResolutionType.Approved : TaskResolutionType.Rejected)
        .withComment("Reviewed the submitted package");
  }

  private static void resolveSkill(Task task, boolean approve) {
    SdkClients.user3Client().tasks().resolve(task.getId().toString(), decision(approve));
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void replacementRequiresItsOwnReview(TestNamespace ns) throws Exception {
    AISkill first =
        createSkill(
            ns,
            List.of(
                new AISkillFile()
                    .withKind("Reference")
                    .withPath("checklist.md")
                    .withContent("first attachment")));
    approveSkill(first);
    String path = "aiSkills/" + first.getId();
    patch(
        path,
        OBJECT_MAPPER.writeValueAsString(
            List.of(
                Map.of("op", "replace", "path", "/instructions", "value", "second instructions"),
                Map.of(
                    "op", "replace", "path", "/description", "value", "Updated skill description"),
                Map.of("op", "replace", "path", "/files/0/content", "value", "second attachment"),
                Map.of(
                    "op",
                    "add",
                    "path",
                    "/files/-",
                    "value",
                    Map.of(
                        "path",
                        "replacement.md",
                        "kind",
                        "Reference",
                        "content",
                        "added by the replacement")))));
    var workingCopy = getResponse(path, "Bearer " + tokenFor(SharedEntities.get().USER3.getName()));
    assertThat(workingCopy.statusCode()).isEqualTo(200);
    AISkill draft = OBJECT_MAPPER.readValue(workingCopy.body(), AISkill.class);
    assertThat(draft.getEntityStatus()).isEqualTo(EntityStatus.DRAFT);
    assertThat(draft.getInstructions()).isEqualTo("second instructions");
    assertThat(draft.getFiles().getFirst().getContent()).isEqualTo("second attachment");
    assertThat(draft.getDescription()).isEqualTo("Updated skill description");
    assertThat(get(publishedPath(first), AISkill.class).getInstructions())
        .isEqualTo(first.getInstructions());
    for (String caller :
        List.of(authToken, "Bearer " + tokenFor(SharedEntities.get().USER2.getName()))) {
      assertSkillDiscoveryOmitsDraftPackage(first, draft, caller);
    }
    Task review = awaitReviewTask(submitSkill(first));
    var manifestRead =
        McpTestUtils.createJsonRpcRequest(
            "resources/read",
            Map.of("uri", AiSkillResource.MANIFEST.uriFor(first.getFullyQualifiedName(), 0)));
    var attachmentRead =
        McpTestUtils.createJsonRpcRequest(
            "resources/read",
            Map.of(
                "uri", AiSkillResource.FILE.uriFor(first.getFullyQualifiedName(), "checklist.md")));
    JsonNode firstManifest =
        OBJECT_MAPPER.readTree(
            executeMcpRequest(manifestRead).at("/result/contents/0/text").asText());
    assertThat(firstManifest.required("files").size()).isEqualTo(1);
    assertThat(executeMcpRequest(attachmentRead).at("/result/contents/0/text").asText())
        .isEqualTo("first attachment");
    assertThat(get(publishedPath(first), AISkill.class).getFiles().getFirst().getContent())
        .isEqualTo("first attachment");
    assertThat(
            executeMcpRequest(instructionsResource(first.getFullyQualifiedName()))
                .at("/result/contents/0/text")
                .asText())
        .isEqualTo(first.getInstructions());
    assertThatThrownBy(
            () ->
                SdkClients.user2Client().tasks().resolve(review.getId().toString(), decision(true)))
        .isInstanceOfSatisfying(
            OpenMetadataException.class, e -> assertThat(e.getStatusCode()).isEqualTo(403));
    resolveSkill(review, false);
    Awaitility.await("replacement rejected")
        .atMost(Duration.ofMinutes(1))
        .untilAsserted(
            () ->
                assertThat(get(path, AISkill.class).getEntityStatus())
                    .isEqualTo(EntityStatus.REJECTED));
    assertThat(get(publishedPath(first), AISkill.class).getInstructions())
        .isEqualTo(first.getInstructions());
    approveSkill(draft);
    for (String stale :
        List.of(
            firstManifest.required("manifestUri").asText(),
            firstManifest.required("instructionsUri").asText(),
            firstManifest.at("/files/0/uri").asText())) {
      var read = McpTestUtils.createJsonRpcRequest("resources/read", Map.of("uri", stale));
      assertThat(executeMcpRequest(read).at("/error/code").asInt()).isEqualTo(-32002);
    }
    assertThat(
            OBJECT_MAPPER
                .readTree(executeMcpRequest(manifestRead).at("/result/contents/0/text").asText())
                .required("files")
                .size())
        .isEqualTo(2);
    assertThat(executeMcpRequest(attachmentRead).at("/result/contents/0/text").asText())
        .isEqualTo("second attachment");
    assertThat(get(publishedPath(first), AISkill.class).getFiles().getFirst().getContent())
        .isEqualTo("second attachment");
  }

  private void assertSkillDiscoveryOmitsDraftPackage(
      AISkill published, AISkill draft, String caller) throws Exception {
    final String fqn = published.getFullyQualifiedName();
    final List<Map<String, Object>> requests =
        List.of(
            Map.of("entityType", Entity.AI_SKILL, "fqn", fqn),
            Map.of("entities", List.of(Entity.AI_SKILL + ":" + fqn)),
            Map.of(
                "entityType",
                Entity.AI_SKILL,
                "fqn",
                fqn,
                "include",
                List.of("quality", "content")));
    for (var request : requests) {
      final JsonNode response =
          executeMcpRequest(
              McpTestUtils.createToolCallRequest("get_entity_details", request), caller);
      assertThat(response.at("/result/isError").asBoolean()).isFalse();
      final JsonNode details = response.at("/result/structuredContent");
      assertThat(details.findValuesAsText("fullyQualifiedName")).contains(fqn);
      assertThat(details.findValuesAsText("description")).contains(draft.getDescription());
      for (String field :
          List.of("instructions", "files", "changeDescription", "incrementalChangeDescription")) {
        assertThat(details.findValues(field)).as("general MCP detail field %s", field).isEmpty();
      }
      assertThat(response.toString())
          .doesNotContain(
              draft.getInstructions(),
              "second attachment",
              "added by the replacement",
              "replacement.md");
      if (request.containsKey("include")) {
        assertThat(response.at("/result/structuredContent/content/content").asText())
            .isEqualTo(published.getInstructions());
      }
    }
  }

  private static AISkill createSkill(TestNamespace ns, List<AISkillFile> files) throws Exception {
    var create =
        new CreateAISkill()
            .withName(ns.shortPrefix("review") + " β+50%")
            .withReviewers(List.of(SharedEntities.get().USER3_REF))
            .withDescription("Review a change")
            .withInstructions("# Review\n\nPreserve [the checklist](./checklist.md).\n")
            .withFiles(files);
    return ns.trackRoot(Entity.AI_SKILL, post("aiSkills", create, AISkill.class));
  }

  private static List<AISkillFile> largeSupportingFiles() {
    List<AISkillFile> files = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      files.add(
          new AISkillFile()
              .withPath("references/ref-" + i + ".md")
              .withKind("Reference")
              .withContent("x".repeat(15_999) + i));
    }
    files.add(
        new AISkillFile()
            .withPath("references/unicode.md")
            .withKind("Reference")
            .withContent("規則 🦉\r\nFollow [this link](https://example.invalid).  \r\n"));
    files.add(new AISkillFile().withPath("empty.txt").withKind("Data").withContent(""));
    files.add(
        new AISkillFile().withPath("source-only.txt").withKind("Reference").withSizeBytes(200));
    return files;
  }

  @Test
  void getEntityDetailsIsDeniedByTagBasedPolicy() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table restricted = createServiceDatabaseSchemaTable("mcp_authz_" + suffix);
    tagTable(restricted.getId().toString(), tagFqn);
    String deniedToken = createUserDeniedByTag(suffix, tagFqn);

    Map<String, Object> call =
        McpTestUtils.createGetEntityToolCall(Entity.TABLE, restricted.getFullyQualifiedName());

    // Admin bypasses the policy and sees the table — proves the denial below is real, not a fluke.
    assertThat(executeMcpRequest(call).toString()).contains("created_at");

    // The non-admin is hit by the tag Deny: no entity data must come back.
    assertThat(executeMcpRequest(call, deniedToken).toString()).doesNotContain("created_at");
  }

  /**
   * The bot attribution a tool call carries has to reach the policy engine. Same user and same
   * table: the REST read is allowed and only the MCP call is denied, so the deny is driven by what
   * is making the call rather than by the user's own permissions.
   */
  @Test
  void getEntityDetailsIsDeniedWhenTheCallCarriesBotAttribution() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table restricted = createServiceDatabaseSchemaTable("mcp_imp_" + suffix);
    tagTable(restricted.getId().toString(), tagFqn);
    String token =
        createUserDeniedByCondition(
            suffix, String.format("isImpersonated() && matchAnyTag('%s')", tagFqn));

    assertThat(getResponse("tables/name/" + restricted.getFullyQualifiedName(), token).statusCode())
        .isEqualTo(200);

    Map<String, Object> call =
        McpTestUtils.createGetEntityToolCall(Entity.TABLE, restricted.getFullyQualifiedName());
    assertThat(executeMcpRequest(call, token).toString()).doesNotContain("created_at");
  }

  /**
   * A Deny whose condition matches the asset's tag must deny lineage as well as details. An
   * unresolved ResourceContext reads the tag as absent, so the Deny never fires and the graph comes
   * back - the fail-open half of #31941.
   */
  @Test
  void lineageToolsHonourTagBasedDeny() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table denied = createServiceDatabaseSchemaTable("mcp_lin_deny_" + suffix);
    tagTable(denied.getId().toString(), tagFqn);
    String token = createUserDeniedByCondition(suffix, String.format("matchAnyTag('%s')", tagFqn));

    assertLineageDenied(denied, token);
  }

  /**
   * The reported case: a Deny on everything *outside* the tagged scope. The tagged asset must stay
   * readable. An unresolved ResourceContext reads every asset as untagged, so the Deny fires on all
   * of them and even the explicitly-allowed one 403s.
   */
  @Test
  void lineageToolsHonourNegatedTagPolicy() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table allowed = createServiceDatabaseSchemaTable("mcp_lin_allow_" + suffix);
    tagTable(allowed.getId().toString(), tagFqn);
    String token = createUserDeniedByCondition(suffix, String.format("!matchAnyTag('%s')", tagFqn));

    JsonNode lineage =
        executeMcpRequest(
            McpTestUtils.createGetLineageToolCall(
                Entity.TABLE, allowed.getFullyQualifiedName(), 1, 1),
            token);
    assertThat(lineage.toString())
        .as("the tagged asset is outside the deny, so its lineage must be readable")
        .doesNotContain("Authorization error")
        .contains(allowed.getFullyQualifiedName());
  }

  /**
   * Authorizing the root is not enough. Under a deny-everything-outside-the-tag policy the root is
   * readable but its neighbour is not, and the neighbour's FQN must not appear in the graph - that
   * identity is exactly what the policy hides.
   */
  @Test
  void lineageHidesNeighboursTheCallerCannotView() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table root = createServiceDatabaseSchemaTable("mcp_lin_root_" + suffix);
    Table upstream = createServiceDatabaseSchemaTable("mcp_lin_up_" + suffix);
    tagTable(root.getId().toString(), tagFqn);
    addLineageEdge(upstream, root);
    String token = createUserDeniedByCondition(suffix, String.format("!matchAnyTag('%s')", tagFqn));

    Map<String, Object> call =
        McpTestUtils.createGetLineageToolCall(Entity.TABLE, root.getFullyQualifiedName(), 1, 1);

    // Control: admin bypasses the policy and sees the neighbour, proving the edge really exists.
    assertThat(executeMcpRequest(call).toString())
        .as("admin must see the upstream neighbour")
        .contains(upstream.getFullyQualifiedName());

    JsonNode restrictedResponse = executeMcpRequest(call, token);
    String restricted = restrictedResponse.toString();
    assertThat(restricted)
        .as("the root is tagged, so the caller reaches the graph at all")
        .doesNotContain("Authorization error")
        .contains(root.getFullyQualifiedName());
    assertThat(restricted)
        .as("the untagged neighbour is denied and must not be named")
        .doesNotContain(upstream.getFullyQualifiedName());
    assertThat(hiddenNodeCount(restrictedResponse))
        .as("and the response must report the neighbour it removed, not read as complete")
        .isEqualTo(1);
  }

  /**
   * A pipeline is edge metadata, not a graph node, so the node filter never sees it. Both endpoint
   * tables are readable here and the edge survives; what must not survive is the denied pipeline's
   * identity. The relationship itself stays, so the caller still learns a pipeline joins these two.
   */
  @Test
  void lineageRedactsAPipelineTheCallerCannotView() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String tagFqn = createRestrictedTag(suffix);
    Table root = createServiceDatabaseSchemaTable("mcp_pipe_root_" + suffix);
    Table upstream = createServiceDatabaseSchemaTable("mcp_pipe_up_" + suffix);
    // Both tables tagged so both stay visible and the edge is returned; the pipeline is not.
    tagTable(root.getId().toString(), tagFqn);
    tagTable(upstream.getId().toString(), tagFqn);
    String pipelineId = createPipeline(suffix);
    addLineageEdge(upstream, root, pipelineId);
    JsonNode pipeline = get("pipelines/" + pipelineId, JsonNode.class);
    String pipelineFqn = pipeline.get("fullyQualifiedName").asText();
    String token =
        createUserDeniedByCondition(
            suffix, String.format("!matchAnyTag('%s')", tagFqn), List.of("all"));

    Map<String, Object> call =
        McpTestUtils.createGetLineageToolCall(Entity.TABLE, root.getFullyQualifiedName(), 1, 1);

    // Control: admin sees the pipeline, proving it is really on the edge.
    assertThat(executeMcpRequest(call).toString())
        .as("admin must see the pipeline that joins the two tables")
        .contains(pipelineFqn);

    // Control: the policy must genuinely deny the pipeline, or the assertions below prove nothing.
    assertThat(
            executeMcpRequest(
                    McpTestUtils.createGetEntityToolCall(Entity.PIPELINE, pipelineFqn), token)
                .toString())
        .as("the restricted caller must not be able to read the pipeline directly")
        .contains("Authorization error");

    String restricted = executeMcpRequest(call, token).toString();
    assertThat(restricted)
        .as("both tables are tagged, so the edge itself must be returned")
        .contains(root.getFullyQualifiedName())
        .contains(upstream.getFullyQualifiedName());
    assertThat(restricted)
        .as("the denied pipeline must not be named")
        .doesNotContain(pipelineFqn)
        .doesNotContain("mcppipe_" + suffix);
    assertThat(restricted)
        .as("but the relationship must still say a pipeline connects them")
        .contains("\"relationshipType\":\"pipeline\"");
  }

  /**
   * One column's lineage out of a table with other consumers: the column is followed across a
   * consumer that renames it, and a table fed only by a different column is left out.
   */
  @Test
  void columnLineageFollowsTheColumnAcrossRenamesAndDropsOtherConsumers() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Table root = createServiceDatabaseSchemaTable("mcp_col_root_" + suffix);
    Table renamed = createServiceDatabaseSchemaTable("mcp_col_mid_" + suffix);
    Table consumer = createServiceDatabaseSchemaTable("mcp_col_end_" + suffix);
    Table unrelated = createServiceDatabaseSchemaTable("mcp_col_other_" + suffix);
    Table unmapped = createServiceDatabaseSchemaTable("mcp_col_unmapped_" + suffix);
    addColumnLineageEdge(root, "id", renamed, "name");
    addColumnLineageEdge(renamed, "name", consumer, "id");
    addColumnLineageEdge(root, "name", unrelated, "name");
    addLineageEdge(root, unmapped);

    String lineage =
        executeMcpRequest(
                McpTestUtils.createGetColumnLineageToolCall(
                    Entity.TABLE, root.getFullyQualifiedName(), columnFqn(root, "id"), 0, 3))
            .toString();

    assertThat(lineage)
        .as("the column is followed through the rename to the final consumer")
        .contains(columnFqn(renamed, "name"))
        .contains(columnFqn(consumer, "id"));
    assertThat(lineage)
        .as("a table fed only by another column is not part of this column's lineage")
        .doesNotContain(unrelated.getFullyQualifiedName());
    assertThat(lineage)
        .as("a table-level edge with no column mappings is reported, not silently dropped")
        .contains("\"columnUnmappedEdges\":1");
  }

  /** A mistyped column must be an error, not an empty graph that reads as "nothing depends on it". */
  @Test
  void columnLineageRejectsAColumnTheTableDoesNotHave() throws Exception {
    Table root =
        createServiceDatabaseSchemaTable(
            "mcp_col_typo_" + UUID.randomUUID().toString().substring(0, 8));

    String lineage =
        executeMcpRequest(
                McpTestUtils.createGetColumnLineageToolCall(
                    Entity.TABLE,
                    root.getFullyQualifiedName(),
                    columnFqn(root, "custmer_id"),
                    0,
                    3))
            .toString();

    assertThat(lineage).contains("is not a column of");
  }

  /**
   * A graph too large for one response must be fully reachable: following nextCursor from the first
   * page returns every edge, each once, where the old behaviour could only advise a shallower depth.
   */
  @Test
  void lineagePagesThroughAGraphTooLargeForOneResponse() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Table root = createServiceDatabaseSchemaTable("mcp_paging_root_" + suffix);
    String largeSql = "SELECT " + "customer_id, order_total, ".repeat(800) + "1";
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      Table consumer = createServiceDatabaseSchemaTable("mcp_paging_" + i + "_" + suffix);
      addSqlLineageEdge(root, consumer, largeSql);
      expected.add(consumer.getFullyQualifiedName());
    }

    List<String> seen = new ArrayList<>();
    int pages = 0;
    String cursor = null;
    do {
      Map<String, Object> options = new HashMap<>();
      options.put("upstreamDepth", 0);
      options.put("downstreamDepth", 1);
      options.put("includeSql", true);
      if (cursor != null) {
        options.put("cursor", cursor);
      }
      JsonNode payload =
          toolPayload(
              executeMcpRequest(
                  McpTestUtils.createGetLineageToolCall(
                      Entity.TABLE, root.getFullyQualifiedName(), options)));
      payload.get("downstream").forEach(edge -> seen.add(edge.get("toFQN").asText()));
      cursor = payload.hasNonNull("nextCursor") ? payload.get("nextCursor").asText() : null;
      pages++;
    } while (cursor != null && pages < 20);

    assertThat(pages).as("eight edges with large SQL cannot fit one response").isGreaterThan(1);
    assertThat(seen)
        .as("every edge is returned exactly once across the pages")
        .containsExactlyInAnyOrderElementsOf(expected);
  }

  /** root -> mid -> far and root -> other, each table in its own service. */
  private record FilterGraph(String suffix, Table root, Table mid, Table far, Table other) {}

  private FilterGraph createFilterGraph() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Table root = createServiceDatabaseSchemaTable("mcp_filter_root_" + suffix);
    Table mid = createServiceDatabaseSchemaTable("mcp_filter_mid_" + suffix);
    Table far = createServiceDatabaseSchemaTable("mcp_filter_far_" + suffix);
    Table other = createServiceDatabaseSchemaTable("mcp_filter_other_" + suffix);
    addLineageEdge(root, mid);
    addLineageEdge(mid, far);
    addLineageEdge(root, other);
    return new FilterGraph(suffix, root, mid, far, other);
  }

  /**
   * An edge is judged by the asset it leads to, before paging: the edge into the wanted service
   * is kept although the hop before it is dropped, and totalEdges counts only what was kept.
   */
  @Test
  void lineageServicesFilterKeepsTheEdgeIntoTheServicePastADroppedHop() throws Exception {
    FilterGraph graph = createFilterGraph();

    JsonNode byService =
        filteredDownstream(
            graph.root(), Map.of("services", List.of(graph.far().getService().getName())));

    JsonNode kept = byService.get("downstream");
    assertThat(kept.size()).isEqualTo(1);
    assertThat(kept.get(0).get("fromFQN").asText()).isEqualTo(graph.mid().getFullyQualifiedName());
    assertThat(kept.get(0).get("toFQN").asText()).isEqualTo(graph.far().getFullyQualifiedName());
    assertThat(byService.get("filteredEdges").asInt()).isEqualTo(2);
    assertThat(byService.get("totalEdges").asInt()).as("filtered before paging").isEqualTo(1);
  }

  /**
   * The permission filter keeps only what stays connected to the root and skips admins, so only a
   * non-admin shows the edge filter runs after it.
   */
  @Test
  void lineageFilterKeepsTheEdgePastADroppedHopForANonAdmin() throws Exception {
    FilterGraph graph = createFilterGraph();
    String tagFqn = createRestrictedTag(graph.suffix());
    for (Table table : List.of(graph.root(), graph.mid(), graph.far(), graph.other())) {
      tagTable(table.getId().toString(), tagFqn);
    }
    String token =
        createUserDeniedByCondition(graph.suffix(), String.format("!matchAnyTag('%s')", tagFqn));

    JsonNode asNonAdmin =
        filteredDownstream(
            graph.root(), Map.of("services", List.of(graph.far().getService().getName())), token);

    assertThat(asNonAdmin.get("downstream").size()).isEqualTo(1);
  }

  /** An owner set on the schema reaches its tables, and names match regardless of case. */
  @Test
  void lineageOwnersFilterMatchesAnOwnerInheritedFromTheSchema() throws Exception {
    FilterGraph graph = createFilterGraph();
    JsonNode team =
        post(
            "teams",
            Map.of("name", "MCP_Filter_Owner_" + graph.suffix(), "teamType", "Group"),
            JsonNode.class);
    patch(
        "databaseSchemas/" + graph.far().getDatabaseSchema().getId(),
        String.format(
            "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\"%s\",\"type\":\"team\"}]}]",
            team.get("id").asText()));

    JsonNode byOwner =
        filteredDownstream(
            graph.root(),
            Map.of("owners", List.of(team.get("name").asText().toLowerCase(Locale.ROOT))));

    assertThat(byOwner.get("downstream").size()).isEqualTo(1);
    assertThat(byOwner.get("downstream").get(0).get("toFQN").asText())
        .isEqualTo(graph.far().getFullyQualifiedName());
    assertThat(byOwner.get("filteredEdges").asInt()).isEqualTo(2);
  }

  /** filteredEdges is always reported, so an emptied graph does not read as "no lineage". */
  @Test
  void lineageFilterReportsFilteredEdgesWhetherItRemovesAllOrNone() throws Exception {
    FilterGraph graph = createFilterGraph();

    JsonNode noTables =
        filteredDownstream(graph.root(), Map.of("excludeEntityTypes", List.of(Entity.TABLE)));
    JsonNode allTables =
        filteredDownstream(graph.root(), Map.of("entityTypes", List.of(Entity.TABLE)));

    assertThat(noTables.get("downstream").size()).isZero();
    assertThat(noTables.get("filteredEdges").asInt()).isEqualTo(3);
    assertThat(allTables.get("downstream").size()).isEqualTo(3);
    assertThat(allTables.get("filteredEdges").asInt()).isZero();
  }

  /** A mistyped entity type is an error naming it, not a filter that silently does nothing. */
  @Test
  void lineageFilterRejectsAnUnknownEntityType() throws Exception {
    Table root =
        createServiceDatabaseSchemaTable(
            "mcp_filter_typo_" + UUID.randomUUID().toString().substring(0, 8));

    String response =
        executeMcpRequest(
                McpTestUtils.createGetLineageToolCall(
                    Entity.TABLE,
                    root.getFullyQualifiedName(),
                    Map.of("excludeEntityTypes", List.of("dashboards"))))
            .toString();

    assertThat(response).contains("Unknown entity type").contains("dashboards");
  }

  /**
   * The unmapped count is taken before the edge filters, so it is the same whatever they name and
   * cannot reveal an asset the caller cannot view; a filtered call says so.
   */
  @Test
  void columnLineageCountsUnmappedEdgesBeforeTheFilters() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Table root = createServiceDatabaseSchemaTable("mcp_colfilter_root_" + suffix);
    Table kept = createServiceDatabaseSchemaTable("mcp_colfilter_kept_" + suffix);
    Table dropped = createServiceDatabaseSchemaTable("mcp_colfilter_dropped_" + suffix);
    addLineageEdge(root, kept);
    addLineageEdge(root, dropped);
    String column = columnFqn(root, "id");

    JsonNode unfiltered = filteredDownstream(root, Map.of("column", column));
    JsonNode byService =
        filteredDownstream(
            root, Map.of("column", column, "services", List.of(kept.getService().getName())));

    assertThat(unfiltered.get("columnUnmappedEdges").asInt()).isEqualTo(2);
    assertThat(byService.get("columnUnmappedEdges").asInt()).isEqualTo(2);
    assertThat(byService.get("message").asText()).contains("taken before entityTypes");
  }

  private JsonNode filteredDownstream(Table root, Map<String, Object> filter) throws Exception {
    return filteredDownstream(root, filter, authToken);
  }

  private JsonNode filteredDownstream(Table root, Map<String, Object> filter, String token)
      throws Exception {
    Map<String, Object> options = new HashMap<>(filter);
    options.put("upstreamDepth", 0);
    options.put("downstreamDepth", 2);
    return toolPayload(
        executeMcpRequest(
            McpTestUtils.createGetLineageToolCall(
                Entity.TABLE, root.getFullyQualifiedName(), options),
            token));
  }

  private void addSqlLineageEdge(Table from, Table to, String sql) throws Exception {
    putLineageEdge(
        Map.of(
            "fromEntity", Map.of("id", from.getId().toString(), "type", Entity.TABLE),
            "toEntity", Map.of("id", to.getId().toString(), "type", Entity.TABLE),
            "lineageDetails", Map.of("sqlQuery", sql)));
  }

  private JsonNode toolPayload(JsonNode response) throws Exception {
    JsonNode content = response.at("/result/content");
    assertThat(content.isArray()).as("tool result must carry content").isTrue();
    return OBJECT_MAPPER.readTree(content.get(0).get("text").asText());
  }

  private static String columnFqn(Table table, String column) {
    return table.getFullyQualifiedName() + "." + column;
  }

  private void assertLineageDenied(Table table, String token) throws Exception {
    String lineage =
        executeMcpRequest(
                McpTestUtils.createGetLineageToolCall(
                    Entity.TABLE, table.getFullyQualifiedName(), 1, 1),
                token)
            .toString();
    assertThat(lineage)
        .as("get_entity_lineage must honour the tag deny")
        .contains("Authorization error");
    assertThat(lineage)
        .as("a denied lineage call must not name the asset")
        .doesNotContain(table.getFullyQualifiedName());
  }

  /** Reads {@code hiddenNodes} out of the tool payload carried in the JSON-RPC result envelope. */
  private int hiddenNodeCount(JsonNode response) throws Exception {
    JsonNode content = response.at("/result/content");
    assertThat(content.isArray()).as("tool result must carry content").isTrue();
    JsonNode payload = OBJECT_MAPPER.readTree(content.get(0).get("text").asText());
    assertThat(payload.has("hiddenNodes")).as("lineage must report hiddenNodes").isTrue();
    return payload.get("hiddenNodes").asInt();
  }

  /**
   * {@code PUT /v1/lineage} answers 200 with an empty body, so it cannot go through {@code put(...,
   * Class)} (which parses the body) or {@code putText} (which sends text/plain).
   */
  private void addLineageEdge(Table from, Table to) throws Exception {
    addLineageEdge(from, to, null);
  }

  private String createPipeline(String suffix) throws Exception {
    String prefix = "mcppipe_" + suffix;
    JsonNode service =
        post(
            "services/pipelineServices",
            Map.of(
                "name",
                prefix + "_svc",
                "serviceType",
                "Airflow",
                "connection",
                Map.of("config", Map.of("type", "Airflow", "hostPort", "http://localhost:8080"))),
            JsonNode.class);
    JsonNode pipeline =
        post(
            "pipelines",
            Map.of("name", prefix, "service", service.get("fullyQualifiedName").asText()),
            JsonNode.class);
    return pipeline.get("id").asText();
  }

  private void addLineageEdge(Table from, Table to, String pipelineId) throws Exception {
    Map<String, Object> edge =
        new java.util.HashMap<>(
            Map.of(
                "fromEntity", Map.of("id", from.getId().toString(), "type", Entity.TABLE),
                "toEntity", Map.of("id", to.getId().toString(), "type", Entity.TABLE)));
    if (pipelineId != null) {
      edge.put(
          "lineageDetails", Map.of("pipeline", Map.of("id", pipelineId, "type", Entity.PIPELINE)));
    }
    putLineageEdge(edge);
  }

  private void addColumnLineageEdge(Table from, String fromColumn, Table to, String toColumn)
      throws Exception {
    Map<String, Object> mapping =
        Map.of(
            "fromColumns",
            List.of(columnFqn(from, fromColumn)),
            "toColumn",
            columnFqn(to, toColumn));
    putLineageEdge(
        Map.of(
            "fromEntity", Map.of("id", from.getId().toString(), "type", Entity.TABLE),
            "toEntity", Map.of("id", to.getId().toString(), "type", Entity.TABLE),
            "lineageDetails", Map.of("columnsLineage", List.of(mapping))));
  }

  private void putLineageEdge(Map<String, Object> edge) throws Exception {
    String body = OBJECT_MAPPER.writeValueAsString(Map.of("edge", edge));
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + "/api/v1/lineage"))
            .header("Content-Type", "application/json")
            .header("Authorization", authToken)
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as("lineage edge must be created").isEqualTo(200);
  }

  private String createRestrictedTag(String suffix) throws Exception {
    String classification = "McpAuthz" + suffix;
    post(
        "classifications",
        Map.of("name", classification, "description", "mcp authz"),
        JsonNode.class);
    JsonNode tag =
        post(
            "tags",
            Map.of("classification", classification, "name", "Restricted", "description", "mcp"),
            JsonNode.class);
    return tag.get("fullyQualifiedName").asText();
  }

  private void tagTable(String tableId, String tagFqn) throws Exception {
    patch(
        "tables/" + tableId,
        String.format(
            "[{\"op\":\"add\",\"path\":\"/tags/0\",\"value\":{\"tagFQN\":\"%s\",\"source\":"
                + "\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}}]",
            tagFqn));
  }

  private String createUserDeniedByTag(String suffix, String tagFqn) throws Exception {
    return createUserDeniedByCondition(suffix, String.format("matchAnyTag('%s')", tagFqn));
  }

  /**
   * A DataConsumer whose extra role denies ViewAll on any table matching {@code condition}. Both
   * polarities matter: {@code matchAnyTag(x)} denies the tagged asset, {@code !matchAnyTag(x)}
   * denies everything else, and an unresolved ResourceContext gets the wrong answer for both.
   */
  private String createUserDeniedByCondition(String suffix, String condition) throws Exception {
    return createUserDeniedByCondition(suffix, condition, List.of("table"));
  }

  private String createUserDeniedByCondition(
      String suffix, String condition, List<String> resources) throws Exception {
    String prefix = "mcpauthz_" + suffix;
    JsonNode policy =
        post(
            "policies",
            Map.of(
                "name",
                prefix + "_policy",
                "rules",
                List.of(
                    Map.of(
                        "name",
                        prefix + "_rule",
                        "resources",
                        resources,
                        "operations",
                        List.of("ViewAll"),
                        "effect",
                        "deny",
                        "condition",
                        condition))),
            JsonNode.class);
    JsonNode role =
        post(
            "roles",
            Map.of(
                "name",
                prefix + "_role",
                "policies",
                List.of(policy.get("fullyQualifiedName").asText())),
            JsonNode.class);
    JsonNode dataConsumer = get("roles/name/DataConsumer", JsonNode.class);
    JsonNode team =
        post(
            "teams",
            Map.of(
                "name",
                prefix + "_team",
                "teamType",
                "Group",
                "defaultRoles",
                List.of(dataConsumer.get("id").asText(), role.get("id").asText())),
            JsonNode.class);
    String email = prefix + "_u@test.openmetadata.org";
    post(
        "users",
        Map.of("name", prefix + "_u", "email", email, "teams", List.of(team.get("id").asText())),
        JsonNode.class);
    return "Bearer " + JwtAuthProvider.tokenFor(email, email, new String[] {}, 3_600);
  }
}
