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
 * This schema defines the Model Context Protocol (MCP) Server configuration
 */
export interface MCPConfiguration {
    /**
     * Browser origins allowed to call the MCP server, matched exactly (for example
     * https://app.example.com). They get CORS headers, and a request to /mcp from any other
     * origin is refused with 403. The server's own origin is always allowed, and an entry of *
     * lets any origin through that check. Requests without an Origin header, from desktop and
     * server-side clients, are not affected.
     */
    allowedOrigins?: string[];
    /**
     * Base URL for MCP OAuth endpoints. Used for OAuth metadata (issuer, endpoints). If not
     * set, falls back to system settings. For clustered deployments, set this to the
     * external-facing URL.
     */
    baseUrl?: string;
    /**
     * HTTP connection timeout in milliseconds for SSO provider metadata fetching. Default:
     * 30000ms (30 seconds)
     */
    connectTimeout?: number;
    /**
     * Enable or disable the MCP server
     */
    enabled?: boolean;
    /**
     * Name of the MCP server
     */
    mcpServerName?: string;
    /**
     * Version of the MCP server
     */
    mcpServerVersion?: string;
    /**
     * Deprecated and ignored. Add the origin to allowedOrigins instead.
     */
    originHeaderUri?: string;
    /**
     * Deprecated and ignored. Every MCP request that carries an Origin header is checked
     * against allowedOrigins and the server's own origin.
     */
    originValidationEnabled?: boolean;
    /**
     * Base path for MCP endpoints
     */
    path?: string;
    /**
     * HTTP read timeout in milliseconds for SSO provider metadata fetching. Default: 30000ms
     * (30 seconds)
     */
    readTimeout?: number;
    /**
     * Most MCP tool calls one user can make in a minute on one server. A call over the limit
     * gets a tool error that says when to retry. Set 0 for no limit. Each server counts its own
     * calls. A change applies right away, on each server as it reloads the setting.
     */
    toolCallsPerMinute?: number;
}
