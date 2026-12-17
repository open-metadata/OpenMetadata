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
     * Exact HTTPS redirect host allowlist, case-insensitive. Empty allows any HTTPS host. No
     * wildcards or suffix matching. Loopback and native redirects are controlled separately.
     * Applies to new registration and new authorization flows.
     */
    allowedRedirectHosts?: string[];
    /**
     * Allow HTTP or HTTPS loopback callbacks for desktop clients.
     */
    allowLoopbackRedirects?: boolean;
    /**
     * Allow private-use URI scheme callbacks for native clients. Disable to require HTTPS or
     * enabled loopback callbacks.
     */
    allowNativeRedirects?: boolean;
    /**
     * Base URL for MCP OAuth endpoints. Used for OAuth metadata (issuer, endpoints). If not
     * set, falls back to system settings. For clustered deployments, set this to the
     * external-facing URL.
     */
    baseUrl?: string;
    /**
     * [DEPRECATED: ignored, to be removed in a later release] Calls to the SSO identity
     * provider use fixed timeouts: 5000 ms to connect and 5000 ms to read.
     */
    connectTimeout?: number;
    /**
     * Names of MCP tools to turn off for every user, admins included. A change applies right
     * away to tool calls and to the next tools/list, on each server as it reloads the setting;
     * an MCP client that already listed the tools sees the change when it lists them again. A
     * name that matches no tool is ignored.
     */
    disabledTools?: string[];
    /**
     * Allow anonymous OAuth client registration. Disabling it stops new registrations but
     * preserves existing clients and grants.
     */
    dynamicClientRegistrationEnabled?: boolean;
    /**
     * Enable or disable the MCP server
     */
    enabled?: boolean;
    /**
     * Distribution-specific MCP settings ignored by OpenMetadata.
     */
    extensions?: { [key: string]: any };
    /**
     * Largest MCP tool response, in characters. Tools return fewer items to stay under it, so
     * it bounds how much of the MCP client's context one call can use. A saved change applies
     * right away on the server that handled the save; other servers in a cluster pick it up on
     * restart.
     */
    maxResponseChars?: number;
    /**
     * Name of the MCP server, reported to clients in initialize. Applies after a restart.
     */
    mcpServerName?: string;
    /**
     * Version of the MCP server, reported to clients in initialize. Applies after a restart.
     */
    mcpServerVersion?: string;
    /**
     * Allowlist of MCP tool names this server offers. An empty list offers every registered
     * tool. Disabled tools and read-only mode still apply. Distributions may define additional
     * values.
     */
    offeredTools?: string[];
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
     * Expose only the MCP tools that do not change metadata (annotated readOnlyHint), for every
     * user including admins. A change applies right away to tool calls and to the next
     * tools/list, on each server as it reloads the setting; an MCP client that already listed
     * the tools sees the change when it lists them again.
     */
    readOnly?: boolean;
    /**
     * [DEPRECATED: ignored, to be removed in a later release] Calls to the SSO identity
     * provider use fixed timeouts: 5000 ms to connect and 5000 ms to read.
     */
    readTimeout?: number;
    /**
     * Most MCP tool calls one user can make in a minute on one server. A call over the limit
     * gets a tool error that says when to retry. Set 0 for no limit. Each server counts its own
     * calls. A change applies right away, on each server as it reloads the setting.
     */
    toolCallsPerMinute?: number;
}
