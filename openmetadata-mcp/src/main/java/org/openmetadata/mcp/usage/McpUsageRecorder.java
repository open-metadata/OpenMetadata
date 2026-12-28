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

package org.openmetadata.mcp.usage;

import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.mcp.McpAppConstants;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Best-effort one-row-per-call writer for MCP tool invocations. Records to the
 * {@code apps_extension_time_series} table reusing the {@code limits} extension type — the same
 * per-app usage bucket CollateAI writes to. Rows are isolated from other apps by
 * {@code appName='McpApplication'}, so the shared extension causes no cross-talk. Pure tracking.
 * No billing, no enforcement, no rate-limiting. A recording failure must never break the tool
 * call, so every code path catches and logs.
 */
public final class McpUsageRecorder {

  private static final Logger LOG = LoggerFactory.getLogger(McpUsageRecorder.class);

  private McpUsageRecorder() {}

  /**
   * Records a tool invocation with the full Phase 3 payload.
   *
   * @param toolName name of the tool that was invoked
   * @param caller who made the call, through which client label, and with which credential
   * @param success true when the tool returned without an error result
   * @param latencyMs wall-clock duration in milliseconds, or null when timing wasn't captured
   * @param errorCategory bucket the failure falls into (null on success or when we couldn't
   *     classify the exception)
   */
  public static void record(
      String toolName,
      McpCaller caller,
      boolean success,
      Long latencyMs,
      McpToolCallUsage.ErrorCategory errorCategory) {
    try {
      App app = resolveMcpApp();
      if (app == null) {
        LOG.debug(
            "McpApplication not initialized, skipping MCP usage record for tool {}", toolName);
        return;
      }
      McpToolCallUsage usage =
          new McpToolCallUsage()
              .withAppId(app.getId())
              .withAppName(app.getName())
              .withTimestamp(System.currentTimeMillis())
              .withExtension(AppExtension.ExtensionType.LIMITS)
              .withToolName(toolName)
              .withUserName(caller.userName())
              .withSuccess(success)
              .withLatencyMs(latencyMs)
              .withErrorCategory(errorCategory)
              .withClientName(caller.clientName())
              .withTokenKind(caller.tokenKind())
              .withOauthClientId(caller.oauthClientId())
              .withActingBotUser(caller.actingBotUser());
      getDao().insert(JsonUtils.pojoToJson(usage), AppExtension.ExtensionType.LIMITS.toString());
    } catch (Exception e) {
      LOG.warn(
          "Failed to record MCP usage for tool={} user={} success={}: {}",
          toolName,
          caller.userName(),
          success,
          e.getMessage());
    }
  }

  /**
   * Read from the repository, not ApplicationContext: Disable takes the app out of the context of
   * the server that handled it, and Enable never puts it back.
   */
  private static App resolveMcpApp() {
    return Entity.findEntityByNameOrNull(
        Entity.APPLICATION, McpAppConstants.MCP_APP_NAME, Include.ALL);
  }

  private static CollectionDAO.AppExtensionTimeSeries getDao() {
    return Entity.getCollectionDAO().appExtensionTimeSeriesDao();
  }
}
