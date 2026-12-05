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

package org.openmetadata.service.apps.bundles.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolStatus;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry.ToolDescriptor;

class McpToolRegistryTest {

  private static final ToolDescriptor SEARCH_TOOL =
      new ToolDescriptor("search_metadata", "Search Metadata", "Search catalog", true, false);
  private static final ToolDescriptor PATCH_TOOL =
      new ToolDescriptor("patch_entity", "Patch Entity", "Patch catalog entity", false, true);

  @AfterEach
  void clearRegistry() {
    McpToolRegistry.setTools(List.of());
  }

  @Test
  void exposesAllToolsEnabledWhenConfigurationIsNullOrDefault() {
    McpToolRegistry.setTools(List.of(SEARCH_TOOL, PATCH_TOOL));

    assertThat(McpToolRegistry.getToolNames()).containsExactly("search_metadata", "patch_entity");
    assertThat(McpToolRegistry.getToolStatuses(null))
        .extracting(
            MCPToolStatus::getName,
            MCPToolStatus::getTitle,
            MCPToolStatus::getReadOnly,
            MCPToolStatus::getDestructive,
            MCPToolStatus::getEnabled)
        .containsExactly(
            tuple("search_metadata", "Search Metadata", true, false, true),
            tuple("patch_entity", "Patch Entity", false, true, true));
    assertThat(McpToolRegistry.getToolStatuses(new MCPConfiguration()))
        .allMatch(MCPToolStatus::getEnabled);
  }

  @Test
  void appliesReadOnlyModeAndDisabledToolsDenylistTogether() {
    McpToolRegistry.setTools(List.of(SEARCH_TOOL, PATCH_TOOL));

    MCPConfiguration readOnlyOnly = new MCPConfiguration().withReadOnly(true);
    assertThat(McpToolRegistry.getToolStatuses(readOnlyOnly))
        .extracting(MCPToolStatus::getName, MCPToolStatus::getEnabled)
        .containsExactly(tuple("search_metadata", true), tuple("patch_entity", false));

    MCPConfiguration combined =
        new MCPConfiguration()
            .withReadOnly(true)
            .withDisabledTools(Set.of("search_metadata", "unknown_tool"));
    assertThat(McpToolRegistry.getToolStatuses(combined))
        .extracting(MCPToolStatus::getName, MCPToolStatus::getEnabled)
        .containsExactly(tuple("search_metadata", false), tuple("patch_entity", false));
  }

  @Test
  void setToolNamesPopulatesFallbackDescriptors() {
    McpToolRegistry.setToolNames(List.of("custom_tool"));

    assertThat(McpToolRegistry.getToolStatuses(new MCPConfiguration()))
        .singleElement()
        .satisfies(
            status -> {
              assertThat(status.getName()).isEqualTo("custom_tool");
              assertThat(status.getTitle()).isEqualTo("custom_tool");
              assertThat(status.getEnabled()).isTrue();
            });
  }

  @Test
  void filtersStatusesByOfferedToolsAllowlistAndCustomServerPredicate() {
    McpToolRegistry.setTools(List.of(SEARCH_TOOL, PATCH_TOOL));

    MCPConfiguration exactAllowlist =
        new MCPConfiguration().withOfferedTools(Set.of("search_metadata"));
    assertThat(McpToolRegistry.getToolStatuses(exactAllowlist))
        .extracting(MCPToolStatus::getName, MCPToolStatus::getEnabled)
        .containsExactly(tuple("search_metadata", true));
    assertThat(McpToolRegistry.getToolNames()).containsExactly("search_metadata", "patch_entity");

    McpToolRegistry.setTools(
        List.of(SEARCH_TOOL, PATCH_TOOL),
        (toolName, cfg) ->
            cfg != null
                && cfg.getOfferedTools() != null
                && cfg.getOfferedTools().contains("write_preset")
                && "patch_entity".equals(toolName));
    MCPConfiguration presetAllowlist =
        new MCPConfiguration().withOfferedTools(Set.of("write_preset")).withReadOnly(true);
    assertThat(McpToolRegistry.getToolStatuses(presetAllowlist))
        .extracting(MCPToolStatus::getName, MCPToolStatus::getEnabled)
        .containsExactly(tuple("patch_entity", false));
  }
}
