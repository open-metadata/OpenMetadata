package org.openmetadata.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.mcp.tools.DefaultToolContext;
import org.openmetadata.mcp.usage.McpUsageRecorder;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;

/**
 * The per-user tool-call limit and the hidden-character filter, through the path every tool call
 * takes. ADR:2026-12-15-mcp-limits-tool-calls-per-user,
 * ADR:2026-12-15-mcp-tool-results-drop-hidden-characters
 */
class McpToolCallGuardsTest {
  private static final McpSchema.Tool TOOL =
      McpSchema.Tool.builder().name("search_metadata").description("search").build();
  private static final McpSchema.CallToolResult SUCCESS =
      McpSchema.CallToolResult.builder()
          .content(List.of(new McpSchema.TextContent("{}")))
          .isError(false)
          .build();

  @Test
  void aCallOverTheUsersToolCallLimitIsRefusedWithARetryHint() {
    DefaultToolContext toolContext = toolReturning(SUCCESS);
    McpServer server = serverFor(toolContext);
    MCPConfiguration oneCallAMinute = new MCPConfiguration().withToolCallsPerMinute(1);

    McpSchema.CallToolResult first = call(server, oneCallAMinute);
    McpSchema.CallToolResult second = call(server, oneCallAMinute);

    assertSame(SUCCESS, first);
    assertTrue(second.isError(), "the second call in the minute is over the limit");
    assertEquals(429, ((Map<?, ?>) second.structuredContent()).get("statusCode"));
    assertTrue(second.content().toString().contains("Try again in a minute"));
    verify(toolContext, times(1)).callToolWithMetadata(any(), any(), any(), any(), any());
  }

  @Test
  void aZeroToolCallLimitNeverRefuses() {
    McpServer server = serverFor(toolReturning(SUCCESS));
    MCPConfiguration unlimited = new MCPConfiguration().withToolCallsPerMinute(0);

    for (int call = 0; call < 3; call++) {
      assertSame(SUCCESS, call(server, unlimited));
    }
  }

  @Test
  void aTextBlockADistributionWritesItselfLosesItsHiddenCharacters() {
    McpSchema.CallToolResult written =
        McpSchema.CallToolResult.builder()
            .content(List.of(new McpSchema.TextContent("Orders‮󠁈 table")))
            .isError(false)
            .build();

    McpSchema.CallToolResult result = call(serverFor(toolReturning(written)), null);

    assertEquals("Orders table", ((McpSchema.TextContent) result.content().getFirst()).text());
  }

  private static DefaultToolContext toolReturning(McpSchema.CallToolResult result) {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenReturn(new DefaultToolContext.CallToolOutcome(result, 0L, null));
    return toolContext;
  }

  private static McpServer serverFor(DefaultToolContext toolContext) {
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(() -> "alice");
    JwtFilter jwtFilter = mock(JwtFilter.class);
    when(jwtFilter.getCatalogSecurityContext(anyString())).thenReturn(securityContext);
    McpServer server = new McpServer(toolContext, null);
    server.jwtFilter = jwtFilter;
    return server;
  }

  private static McpSchema.CallToolResult call(McpServer server, MCPConfiguration mcpConfig) {
    try (MockedStatic<SecurityConfigurationManager> config =
            mockStatic(SecurityConfigurationManager.class);
        MockedStatic<McpUsageRecorder> usage = mockStatic(McpUsageRecorder.class)) {
      config.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(mcpConfig);
      return server
          .getTool(TOOL)
          .callHandler()
          .apply(
              McpTransportContext.create(Map.of("Authorization", "Bearer token")),
              mock(McpSchema.CallToolRequest.class));
    }
  }
}
