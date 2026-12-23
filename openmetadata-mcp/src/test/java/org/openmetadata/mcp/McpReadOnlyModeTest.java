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

package org.openmetadata.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncListFilter;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.mcp.prompts.DefaultPromptsContext;
import org.openmetadata.mcp.tools.DefaultToolContext;
import org.openmetadata.mcp.usage.McpUsageRecorder;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;

class McpReadOnlyModeTest {

  private static final String TOKEN = "token";
  private static final String SEARCH_METADATA = "search_metadata";
  private static final String SEMANTIC_SEARCH = "semantic_search";
  private static final String ONTOLOGY_DESCRIBE = "ontology_describe";
  private static final String ONTOLOGY_PRESET = "ontology";

  private static final Set<String> WITHHELD_TOOLS =
      Set.of(
          DefaultToolContext.CREATE_TERM_RELATION,
          "create_entity",
          "patch_entity",
          "create_lineage",
          "create_test_case",
          "describe_entity_type");

  private static final MCPConfiguration READ_ONLY = new MCPConfiguration().withReadOnly(true);

  private static final McpSchema.CallToolResult SUCCESS =
      McpSchema.CallToolResult.builder()
          .content(List.of(McpSchema.TextContent.builder("{}").build()))
          .isError(false)
          .build();

  @Test
  void readOnlyModeWithholdsTheWriteToolsAndKeepsTheReadTools() {
    List<McpSchema.Tool> tools = new McpServer().getTools();

    List<String> exposed = names(exposed(tools, READ_ONLY));

    WITHHELD_TOOLS.forEach(tool -> assertFalse(exposed.contains(tool), tool + " is a write tool"));
    assertEquals(tools.size() - WITHHELD_TOOLS.size(), exposed.size());
    assertTrue(exposed.contains("search_metadata"));
  }

  @Test
  void relationSuggestionsRespectWriteControls() {
    final String name = DefaultToolContext.CREATE_TERM_RELATION;
    assertTrue(names(exposed(new McpServer().getTools(), new MCPConfiguration())).contains(name));
    assertTrue(call(succeedingToolContext(), name, READ_ONLY).isError());
    assertTrue(call(succeedingToolContext(), name, configOffering(SEARCH_METADATA)).isError());
    assertTrue(
        call(succeedingToolContext(), name, new MCPConfiguration().withDisabledTools(Set.of(name)))
            .isError());
  }

  @Test
  void aToolWithoutAReadOnlyHintIsWithheld() {
    McpSchema.Tool unannotated =
        McpSchema.Tool.builder("unannotated", Map.of("type", "object")).build();

    assertTrue(exposed(List.of(unannotated), READ_ONLY).isEmpty());
  }

  @Test
  void everyToolIsExposedWhenReadOnlyIsOffOrUnset() {
    List<McpSchema.Tool> tools = new McpServer().getTools();

    assertEquals(tools, exposed(tools, new MCPConfiguration()));
    assertEquals(tools, exposed(tools, null));
  }

  @Test
  void aRegisteredWriteToolIsRefusedOnceReadOnlyIsTurnedOn() {
    DefaultToolContext toolContext = succeedingToolContext();

    McpSchema.CallToolResult result = callInReadOnlyMode(toolContext, "patch_entity");

    assertTrue(result.isError(), "patch_entity must not run in read-only mode");
    assertEquals(403, ((Map<?, ?>) result.structuredContent()).get("statusCode"));
    verify(toolContext, never()).callToolWithMetadata(any(), any(), any(), any(), any());
  }

  @Test
  void aReadToolStillRunsInReadOnlyMode() {
    assertSame(SUCCESS, callInReadOnlyMode(succeedingToolContext(), "search_metadata"));
  }

  @Test
  void aCallOverTheUsersToolCallLimitIsRefusedWithARetryHint() {
    DefaultToolContext toolContext = succeedingToolContext();
    McpServer server = new McpServer(toolContext, new DefaultPromptsContext());
    MCPConfiguration oneCallAMinute = new MCPConfiguration().withToolCallsPerMinute(1);

    McpSchema.CallToolResult first = call(server, SEARCH_METADATA, oneCallAMinute);
    McpSchema.CallToolResult second = call(server, SEARCH_METADATA, oneCallAMinute);

    assertSame(SUCCESS, first);
    assertTrue(second.isError(), "the second call in the minute is over the limit");
    assertEquals(429, ((Map<?, ?>) second.structuredContent()).get("statusCode"));
    assertTrue(second.content().toString().contains("Try again in a minute"));
    verify(toolContext, times(1)).callToolWithMetadata(any(), any(), any(), any(), any());
  }

  @Test
  void aTextBlockADistributionWritesItselfLosesItsHiddenCharacters() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    McpSchema.CallToolResult written =
        McpSchema.CallToolResult.builder()
            .content(
                List.of(McpSchema.TextContent.builder("Orders\u202E\uDB40\uDC48 table").build()))
            .isError(false)
            .build();
    when(toolContext.callToolWithMetadata(any(), any(), any(), any(), any()))
        .thenReturn(new DefaultToolContext.CallToolOutcome(written, 1L, null));

    McpSchema.CallToolResult result =
        call(new McpServer(toolContext, new DefaultPromptsContext()), SEARCH_METADATA, null);

    assertEquals("Orders table", ((McpSchema.TextContent) result.content().getFirst()).text());
  }

  @Test
  void aZeroToolCallLimitNeverRefuses() {
    McpServer server = new McpServer(succeedingToolContext(), new DefaultPromptsContext());
    MCPConfiguration unlimited = new MCPConfiguration().withToolCallsPerMinute(0);

    for (int call = 0; call < 3; call++) {
      assertSame(SUCCESS, call(server, SEARCH_METADATA, unlimited));
    }
  }

  @Test
  void aDisabledToolIsWithheldAndAnUnknownNameIsIgnored() {
    List<McpSchema.Tool> tools = new McpServer().getTools();
    MCPConfiguration config =
        new MCPConfiguration().withDisabledTools(Set.of("semantic_search", "no_such_tool"));

    List<String> exposed = names(exposed(tools, config));

    assertFalse(exposed.contains("semantic_search"));
    assertEquals(tools.size() - 1, exposed.size());
  }

  @Test
  void aRegisteredDisabledToolIsRefusedOnEveryCall() {
    DefaultToolContext toolContext = succeedingToolContext();
    MCPConfiguration config = new MCPConfiguration().withDisabledTools(Set.of("search_metadata"));

    McpSchema.CallToolResult result = call(toolContext, "search_metadata", config);

    assertTrue(result.isError(), "a disabled tool must not run");
    assertEquals(403, ((Map<?, ?>) result.structuredContent()).get("statusCode"));
    verify(toolContext, never()).callToolWithMetadata(any(), any(), any(), any(), any());
  }

  @Test
  void disablingEntityDetailsAlsoClosesAnAlreadyDiscoveredSkillResource() {
    String toolName = "get_entity_details";
    String revision = UUID.randomUUID() + "-0.2";
    String manifestUri = AiSkillResource.RELEASE_MANIFEST.uriFor("review", revision, 0);
    String instructions = "# Review";
    var toolContext = mock(DefaultToolContext.class);
    var success =
        McpSchema.CallToolResult.builder()
            .content(List.of())
            .structuredContent(
                Map.of(
                    "path",
                    AiSkillResource.INSTRUCTIONS_PATH,
                    "text",
                    instructions,
                    "revision",
                    revision,
                    "manifestUri",
                    manifestUri,
                    "digest",
                    "sha256:" + DigestUtils.sha256Hex(instructions),
                    "sizeBytes",
                    instructions.length()))
            .isError(false)
            .build();
    when(toolContext.callToolWithMetadata(any(), any(), any(), any(), any()))
        .thenReturn(new DefaultToolContext.CallToolOutcome(success, 0L, null));
    McpServer server = new McpServer(toolContext, new DefaultPromptsContext());
    server.jwtFilter = jwtFilterFor("alice");
    var read =
        AiSkillResource.INSTRUCTIONS.template(server.getTool(toolNamed(toolName))).readHandler();
    var request = new McpSchema.ReadResourceRequest(AiSkillResource.INSTRUCTIONS.uriFor("review"));
    try (var config = mockStatic(SecurityConfigurationManager.class);
        var usage = mockStatic(McpUsageRecorder.class)) {
      config.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(READ_ONLY);
      assertEquals(
          instructions,
          ((McpSchema.TextResourceContents)
                  read.apply(callerContext(), request).contents().getFirst())
              .text());

      config
          .when(SecurityConfigurationManager::getCurrentMcpConfig)
          .thenReturn(new MCPConfiguration().withDisabledTools(Set.of(toolName)));
      var uris =
          Map.of(
              AiSkillResource.INSTRUCTIONS, request.uri(),
              AiSkillResource.MANIFEST, AiSkillResource.MANIFEST.uriFor("review", 0),
              AiSkillResource.FILE, AiSkillResource.FILE.uriFor("review", "refs/check.md"),
              AiSkillResource.RELEASE_MANIFEST, manifestUri,
              AiSkillResource.RELEASE_FILE,
                  AiSkillResource.RELEASE_FILE.uriFor("review", revision, "refs/check.md", 0));
      uris.forEach(
          (resource, uri) -> {
            var handler = resource.template(server.getTool(toolNamed(toolName))).readHandler();
            var refused =
                assertThrows(
                    McpError.class,
                    () -> handler.apply(callerContext(), new McpSchema.ReadResourceRequest(uri)));
            assertEquals(-32002, refused.getJsonRpcError().code());
          });
    }
  }

  @Test
  void theServerClientsReachHidesWriteToolsInReadOnlyMode() {
    List<String> listed = listTools(READ_ONLY);

    WITHHELD_TOOLS.forEach(tool -> assertFalse(listed.contains(tool), tool + " is a write tool"));
    assertTrue(listed.contains(SEARCH_METADATA));
  }

  @Test
  void nonEmptyAllowlistOffersOnlyExactMatches() {
    assertEquals(List.of(SEARCH_METADATA), listTools(configOffering(SEARCH_METADATA, "semantic")));
  }

  @Test
  void emptyAllowlistOffersEveryRegisteredTool() {
    assertEquals(
        Set.copyOf(names(new McpServer().getTools())), Set.copyOf(listTools(configOffering())));
  }

  @Test
  void reuseDisabledToolErrorWhenACallIsOutsideTheAllowlist() {
    var toolContext = succeedingToolContext();
    var disabled = new MCPConfiguration().withDisabledTools(Set.of(SEMANTIC_SEARCH));

    var refused = call(toolContext, SEMANTIC_SEARCH, configOffering(SEARCH_METADATA));

    assertTrue(refused.isError());
    assertEquals(call(toolContext, SEMANTIC_SEARCH, disabled), refused);
  }

  @Test
  void disabledToolsStillWinOverTheAllowlist() {
    var config =
        configOffering(SEARCH_METADATA, SEMANTIC_SEARCH).withDisabledTools(Set.of(SEMANTIC_SEARCH));

    assertEquals(List.of(SEARCH_METADATA), listTools(config));
    assertTrue(call(succeedingToolContext(), SEMANTIC_SEARCH, config).isError());
  }

  @Test
  void readOnlyModeStillWinsOverTheAllowlist() {
    var config = configOffering(SEARCH_METADATA, "patch_entity").withReadOnly(true);

    assertEquals(List.of(SEARCH_METADATA), listTools(config));
    assertTrue(call(succeedingToolContext(), "patch_entity", config).isError());
  }

  // Checked on any other thread, a visible tool can go missing from the list:
  // ADR:2026-12-22-mcp-calls-run-on-the-request-thread
  @Test
  void toolsListChecksEveryToolOnTheRequestThread() {
    final Set<Thread> checkedOn = ConcurrentHashMap.newKeySet();

    listTools(
        new McpServer(),
        () -> {
          checkedOn.add(Thread.currentThread());
          return READ_ONLY;
        });

    assertEquals(Set.of(Thread.currentThread()), checkedOn);
  }

  @Test
  void toolsListUsesTheDistributionAllowlist() {
    final var config = configOffering(ONTOLOGY_PRESET, SEMANTIC_SEARCH);

    assertEquals(List.of(ONTOLOGY_DESCRIBE), listTools(new PresetServer(), config));
  }

  @Test
  void toolCallsUseTheDistributionAllowlist() {
    final var server = new PresetServer();
    final var config = configOffering(ONTOLOGY_PRESET, SEMANTIC_SEARCH);

    final var offered = call(server, ONTOLOGY_DESCRIBE, config);
    final var refused = call(server, SEMANTIC_SEARCH, config);

    assertFalse(offered.isError(), () -> offered.content().toString());
    assertTrue(refused.isError());
    assertEquals(403, ((Map<?, ?>) refused.structuredContent()).get("statusCode"));
  }

  private static final class PresetServer extends McpServer {
    @Override
    protected boolean isOfferedByAllowlist(McpSchema.Tool tool, MCPConfiguration config) {
      final Set<String> offered = config == null ? null : config.getOfferedTools();
      return offered != null && offered.contains(ONTOLOGY_PRESET)
          ? ONTOLOGY_DESCRIBE.equals(tool.name())
          : super.isOfferedByAllowlist(tool, config);
    }
  }

  private static MCPConfiguration configOffering(String... names) {
    return JsonUtils.convertValueLenient(
        Map.of("offeredTools", List.of(names)), MCPConfiguration.class);
  }

  private static List<String> listTools(MCPConfiguration config) {
    return listTools(new McpServer(), config);
  }

  private static List<String> listTools(McpServer mcpServer, MCPConfiguration config) {
    return listTools(mcpServer, () -> config);
  }

  private static List<String> listTools(McpServer mcpServer, Supplier<MCPConfiguration> config) {
    McpStatelessServerTransport transport = mock(McpStatelessServerTransport.class);
    McpStatelessSyncServer server =
        mcpServer.buildServer(transport, mcpServer.buildServerCapabilities(), config);
    mcpServer.addToolsToServer(server, mcpServer.getTools());
    ArgumentCaptor<McpStatelessServerHandler> handler =
        ArgumentCaptor.forClass(McpStatelessServerHandler.class);
    verify(transport).setMcpHandler(handler.capture());

    McpSchema.JSONRPCResponse response =
        handler
            .getValue()
            .handleRequest(
                McpTransportContext.EMPTY,
                new McpSchema.JSONRPCRequest(McpSchema.METHOD_TOOLS_LIST, 1))
            .block();

    return names(((McpSchema.ListToolsResult) response.result()).tools());
  }

  @Test
  void toolsListFollowsTheSettingWithoutARestart() {
    AtomicReference<MCPConfiguration> config = new AtomicReference<>(new MCPConfiguration());
    McpSyncListFilter<McpSchema.Tool> filter = new McpServer().toolFilter(config::get);
    McpSchema.Tool patchEntity = toolNamed("patch_entity");

    assertTrue(filter.isVisible(McpTransportContext.EMPTY, patchEntity));
    config.set(READ_ONLY);
    assertFalse(filter.isVisible(McpTransportContext.EMPTY, patchEntity));
    config.set(new MCPConfiguration().withDisabledTools(Set.of("patch_entity")));
    assertFalse(filter.isVisible(McpTransportContext.EMPTY, patchEntity));
    config.set(new MCPConfiguration());
    assertTrue(filter.isVisible(McpTransportContext.EMPTY, patchEntity));
  }

  private static List<McpSchema.Tool> exposed(List<McpSchema.Tool> tools, MCPConfiguration config) {
    McpSyncListFilter<McpSchema.Tool> filter = new McpServer().toolFilter(() -> config);
    return tools.stream()
        .filter(tool -> filter.isVisible(McpTransportContext.EMPTY, tool))
        .toList();
  }

  private static DefaultToolContext succeedingToolContext() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), any(), any(), any()))
        .thenReturn(new DefaultToolContext.CallToolOutcome(SUCCESS, 0L, null));
    return toolContext;
  }

  private static McpSchema.CallToolResult callInReadOnlyMode(
      DefaultToolContext toolContext, String toolName) {
    return call(toolContext, toolName, READ_ONLY);
  }

  private static McpSchema.CallToolResult call(
      DefaultToolContext toolContext, String toolName, MCPConfiguration mcpConfig) {
    return call(new McpServer(toolContext, new DefaultPromptsContext()), toolName, mcpConfig);
  }

  private static McpSchema.CallToolResult call(
      McpServer server, String toolName, MCPConfiguration mcpConfig) {
    server.jwtFilter = jwtFilterFor("alice");
    McpSchema.CallToolRequest request =
        McpSchema.CallToolRequest.builder(toolName).arguments(Map.of()).build();

    try (MockedStatic<SecurityConfigurationManager> config =
            mockStatic(SecurityConfigurationManager.class);
        MockedStatic<McpUsageRecorder> usage = mockStatic(McpUsageRecorder.class)) {
      config.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(mcpConfig);
      return server.getTool(toolNamed(toolName)).callHandler().apply(callerContext(), request);
    }
  }

  private static McpSchema.Tool toolNamed(String name) {
    return new McpServer()
        .getTools().stream().filter(tool -> tool.name().equals(name)).findFirst().orElseThrow();
  }

  private static JwtFilter jwtFilterFor(String userName) {
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(() -> userName);
    JwtFilter jwtFilter = mock(JwtFilter.class);
    when(jwtFilter.getCatalogSecurityContext(TOKEN)).thenReturn(securityContext);
    return jwtFilter;
  }

  private static McpTransportContext callerContext() {
    return McpTransportContext.create(
        Map.of(AuthEnrichedMcpContextExtractor.AUTHORIZATION_HEADER, TOKEN));
  }

  private static List<String> names(List<McpSchema.Tool> tools) {
    return tools.stream().map(McpSchema.Tool::name).toList();
  }
}
