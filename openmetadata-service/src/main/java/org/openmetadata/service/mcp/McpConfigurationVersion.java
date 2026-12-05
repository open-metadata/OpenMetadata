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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.EntityUtil;

/**
 * Version tokens for the two independently edited halves of {@code mcpConfiguration}: the general
 * server settings and the tool policy ({@code readOnly} + {@code disabledTools}). Clients echo a
 * token on {@code If-Match} so a save based on a stale read answers 412 instead of overwriting a
 * newer one, while a tool-policy save never invalidates a general-settings token or vice versa. See
 * ADR:2026-11-25-mcp-configuration-writes-are-cas-guarded-and-audited.
 */
public final class McpConfigurationVersion {
  private static final String QUOTE = "\"";
  private static final String WEAK_PREFIX = "W/";
  private static final String ANY_VERSION = "*";

  private McpConfigurationVersion() {}

  public static String ofGeneralSettings(final MCPConfiguration configuration) {
    return EntityUtil.hash(JsonUtils.pojoToJson(withoutToolPolicy(configuration)));
  }

  public static String ofToolPolicy(final MCPConfiguration configuration) {
    return hashToolPolicy(configuration.getReadOnly(), configuration.getDisabledTools());
  }

  public static String ofToolPolicy(final MCPToolPolicy policy) {
    return hashToolPolicy(policy.getReadOnly(), policy.getDisabledTools());
  }

  public static String toETag(final String version) {
    return QUOTE + version + QUOTE;
  }

  /** The version a client expects, or null when it sent no precondition or {@code *}. */
  public static String fromIfMatch(final String ifMatchHeader) {
    String result = null;
    if (!nullOrEmpty(ifMatchHeader) && !ANY_VERSION.equals(ifMatchHeader.trim())) {
      final String trimmed = ifMatchHeader.trim();
      final String strong =
          trimmed.startsWith(WEAK_PREFIX) ? trimmed.substring(WEAK_PREFIX.length()) : trimmed;
      result = strong.replace(QUOTE, "");
    }
    return result;
  }

  private static String hashToolPolicy(final Boolean readOnly, final Set<String> disabledTools) {
    final MCPToolPolicy canonical =
        new MCPToolPolicy()
            .withReadOnly(Boolean.TRUE.equals(readOnly))
            .withDisabledTools(sortedNonNull(disabledTools));
    return EntityUtil.hash(JsonUtils.pojoToJson(canonical));
  }

  private static MCPConfiguration withoutToolPolicy(final MCPConfiguration configuration) {
    return JsonUtils.convertValue(configuration, MCPConfiguration.class)
        .withReadOnly(false)
        .withDisabledTools(Set.of());
  }

  private static Set<String> sortedNonNull(final Set<String> toolNames) {
    final Set<String> sorted = new TreeSet<>();
    if (toolNames != null) {
      toolNames.stream().filter(Objects::nonNull).forEach(sorted::add);
    }
    return sorted;
  }
}
