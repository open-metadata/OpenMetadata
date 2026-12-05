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

package org.openmetadata.service.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;

class McpConfigurationVersionTest {

  @Test
  void ifMatchAcceptsStrongWeakAndBareTokensAndTreatsWildcardAsNoPrecondition() {
    assertThat(McpConfigurationVersion.fromIfMatch("\"abc\"")).isEqualTo("abc");
    assertThat(McpConfigurationVersion.fromIfMatch("W/\"abc\"")).isEqualTo("abc");
    assertThat(McpConfigurationVersion.fromIfMatch(" abc ")).isEqualTo("abc");
    assertThat(McpConfigurationVersion.fromIfMatch("*")).isNull();
    assertThat(McpConfigurationVersion.fromIfMatch("")).isNull();
    assertThat(McpConfigurationVersion.fromIfMatch(null)).isNull();
    assertThat(McpConfigurationVersion.toETag("abc")).isEqualTo("\"abc\"");
  }

  @Test
  void toolPolicyVersionIgnoresOrderAndGeneralSettings() {
    final MCPConfiguration first =
        new MCPConfiguration()
            .withBaseUrl("https://one.example")
            .withReadOnly(true)
            .withDisabledTools(new LinkedHashSet<>(List.of("b", "a")));
    final MCPConfiguration second =
        new MCPConfiguration()
            .withBaseUrl("https://two.example")
            .withReadOnly(true)
            .withDisabledTools(new LinkedHashSet<>(List.of("a", "b")));
    final MCPToolPolicy policy =
        new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of("a", "b"));

    assertThat(McpConfigurationVersion.ofToolPolicy(first))
        .isEqualTo(McpConfigurationVersion.ofToolPolicy(second))
        .isEqualTo(McpConfigurationVersion.ofToolPolicy(policy));
    assertThat(McpConfigurationVersion.ofToolPolicy(first.withReadOnly(false)))
        .isNotEqualTo(McpConfigurationVersion.ofToolPolicy(second));
  }

  @Test
  void generalSettingsVersionIgnoresToolPolicyButTracksServerSettings() {
    final MCPConfiguration base = new MCPConfiguration().withBaseUrl("https://one.example");
    final String version = McpConfigurationVersion.ofGeneralSettings(base);

    assertThat(
            McpConfigurationVersion.ofGeneralSettings(
                new MCPConfiguration()
                    .withBaseUrl("https://one.example")
                    .withReadOnly(true)
                    .withDisabledTools(Set.of("patch_entity"))))
        .isEqualTo(version);
    assertThat(
            McpConfigurationVersion.ofGeneralSettings(
                new MCPConfiguration().withBaseUrl("https://two.example")))
        .isNotEqualTo(version);
  }
}
