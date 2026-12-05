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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.dropwizard.core.setup.Environment;
import io.dropwizard.jetty.MutableServletContextHandler;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry.ToolDescriptor;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.JwtFilter;

class McpToolRegistryDescriptorsTest {

  private static final Set<String> WRITE_TOOLS =
      Set.of(
          "create_entity",
          "patch_entity",
          "create_lineage",
          "create_test_case",
          "describe_entity_type");

  private static final Set<String> DESTRUCTIVE_TOOLS =
      Set.of("patch_entity", "create_lineage", "create_test_case");

  @Test
  void descriptorsReflectCatalogMetadataAndReadOnlyWithholdingRules() {
    final List<ToolDescriptor> descriptors =
        McpServer.toToolDescriptors(new McpServer().getTools());
    final Map<String, ToolDescriptor> byName =
        descriptors.stream().collect(Collectors.toMap(ToolDescriptor::name, Function.identity()));

    assertThat(descriptors).isNotEmpty();
    assertThat(descriptors)
        .allSatisfy(
            descriptor -> {
              assertThat(descriptor.title()).isNotBlank();
              assertThat(descriptor.description()).isNotBlank();
            });
    WRITE_TOOLS.forEach(name -> assertThat(byName.get(name).readOnly()).as(name).isFalse());
    DESTRUCTIVE_TOOLS.forEach(name -> assertThat(byName.get(name).destructive()).as(name).isTrue());
    assertThat(byName.get("search_metadata").readOnly()).isTrue();
    assertThat(byName.get("search_metadata").destructive()).isFalse();
  }

  @Test
  void addToolsToServerReturnsOnlyToolsAcceptedBySdk() {
    final McpServer mcpServer = new McpServer();
    final List<McpSchema.Tool> tools = mcpServer.getTools().subList(0, 2);
    final McpStatelessSyncServer sdkServer = mock(McpStatelessSyncServer.class);
    doNothing()
        .doThrow(new IllegalArgumentException("Invalid inputSchema"))
        .when(sdkServer)
        .addTool(any());

    mcpServer.addToolsToServer(sdkServer, tools);

    assertThat(mcpServer.registeredTools()).containsExactly(tools.get(0));
  }

  @Test
  void failedInitializationRegistersNoTools() {
    final Environment environment = mock(Environment.class);
    when(environment.getApplicationContext()).thenReturn(mock(MutableServletContextHandler.class));
    final McpServer failingServer =
        new McpServer() {
          @Override
          JwtFilter newJwtFilter(
              AuthenticationConfiguration authConfig, AuthorizerConfiguration authzConfig) {
            return mock(JwtFilter.class);
          }

          @Override
          protected McpSchema.ServerCapabilities buildServerCapabilities() {
            throw new IllegalStateException("Transport setup failed");
          }
        };

    McpToolRegistry.setToolNames(List.of("stale_tool"));
    try {
      failingServer.initializeMcpServer(
          environment,
          mock(Authorizer.class),
          mock(Limits.class),
          new OpenMetadataApplicationConfig());

      assertThat(McpToolRegistry.getToolNames()).isEmpty();
      assertThat(McpToolRegistry.getToolStatuses(null)).isEmpty();
    } finally {
      McpToolRegistry.setTools(List.of());
    }
  }
}
