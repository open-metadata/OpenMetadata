/*
 *  Copyright 2026 Collate.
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
/**
 * Single MCP tool-call usage record. One row written per tool invocation to the
 * apps_extension_time_series table with extension='limits' (reusing the existing per-app
 * usage extension; rows are isolated by appName='McpApplication'). Used to surface MCP
 * traffic as a product growth metric. Not billed, no enforcement.
 */
export interface MCPToolCallUsage {
    /**
     * User name of the bot that made the call as userName through X-Impersonate-User. Absent
     * when the caller acted as itself.
     */
    actingBotUser?: string;
    /**
     * Unique identifier of the McpApplication.
     */
    appId?: string;
    /**
     * Name of the application (McpApplication).
     */
    appName?: string;
    /**
     * Best-effort name of the calling MCP client (Claude Desktop / Cursor / VS Code / CLI /
     * claude-cli). Extracted from the User-Agent header by AuthEnrichedMcpContextExtractor.
     * Empty when the client did not identify itself. Bounded to 64 chars because the source
     * header is attacker-controlled.
     */
    clientName?: string;
    /**
     * Populated only when success=false. Drives the 'Failed' tile subtext and the
     * errorByCategory aggregate on the Billing > MCP page.
     */
    errorCategory?: ErrorCategory;
    extension:      ExtensionType;
    /**
     * Wall-clock duration of the tool call in milliseconds. Measured around
     * DefaultToolContext.callTool(). Null when timing was not captured (e.g. legacy rows
     * written before Phase 3).
     */
    latencyMs?: number;
    /**
     * MCP OAuth client the access token was issued to. Set only when tokenKind is OAuth.
     */
    oauthClientId?: string;
    /**
     * True if the tool call returned without an error result.
     */
    success?: boolean;
    /**
     * Time the tool call completed (epoch millis, UTC).
     */
    timestamp?: number;
    /**
     * Kind of credential that made the call. Absent on rows written before it was recorded.
     */
    tokenKind?: TokenKind;
    /**
     * Name of the MCP tool that was invoked (e.g. search_metadata, create_glossary, nlq_search).
     */
    toolName?: string;
    /**
     * Principal name from the MCP request's security context.
     */
    userName?: string;
}

/**
 * Populated only when success=false. Drives the 'Failed' tile subtext and the
 * errorByCategory aggregate on the Billing > MCP page.
 *
 * Coarse bucket for failed tool invocations. Drives the 'Failed' tile subtext and the
 * errorByCategory aggregate on the redesigned Billing > MCP page.
 */
export enum ErrorCategory {
    Auth = "AUTH",
    Internal = "INTERNAL",
    Other = "OTHER",
    RateLimit = "RATE_LIMIT",
    Timeout = "TIMEOUT",
    Validation = "VALIDATION",
}

/**
 * Extension type.
 */
export enum ExtensionType {
    Custom = "custom",
    Limits = "limits",
    Status = "status",
}

/**
 * Kind of credential that made the call. Absent on rows written before it was recorded.
 *
 * Kind of credential that made the call. OAuth is an access token from an MCP client's
 * sign-in; Other is any other token, such as a login session or an identity provider's
 * token.
 */
export enum TokenKind {
    Bot = "Bot",
    OAuth = "OAuth",
    Other = "Other",
    PersonalAccessToken = "PersonalAccessToken",
}
