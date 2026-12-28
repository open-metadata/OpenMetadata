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
 * One page of MCP connections, most recently used first.
 */
export interface MCPConnectionList {
    data:    MCPConnection[];
    paging?: Paging;
}

/**
 * One user's access to the MCP server, for the administrator connections view: a live MCP
 * OAuth sign-in, or the tool calls a user made through one client in the window. Never
 * includes tokens.
 */
export interface MCPConnection {
    /**
     * For Bot rows, the bot that made the calls as the user, or else the bot that owns the
     * user. Absent when no bot owns it.
     */
    botName?: string;
    /**
     * Tool calls in the window. For OAuth, set only when the grant made calls in the window.
     */
    calls?: number;
    /**
     * MCP OAuth client ID. Set only when kind is OAuth.
     */
    clientId?: string;
    /**
     * Registered name of the MCP OAuth client, or for other kinds the client label taken from
     * the User-Agent header.
     */
    clientName?: string;
    /**
     * For a live OAuth grant, when the user signed in to the client. Otherwise, the first call
     * in the window.
     */
    connectedSince?: number;
    /**
     * For PersonalAccessToken and Unknown rows, whether the user currently holds a personal
     * access token.
     */
    hasPersonalAccessTokens?: boolean;
    kind:                     ConnectionKind;
    /**
     * For OAuth, the grant's last token refresh, or its sign-in when it was never refreshed.
     * Absent when the grant has ended, so there is nothing to revoke.
     */
    lastRefreshedAt?: number;
    /**
     * Last tool call in the window. For OAuth, set only when the grant made calls in the window.
     */
    lastUsed?: number;
    /**
     * User the grant belongs to or the calls ran as.
     */
    userName: string;
}

/**
 * OAuth: an MCP OAuth grant on one client, with the calls made through it; a grant that has
 * ended shows only its calls. PersonalAccessToken: tool calls made with a personal access
 * token. Bot: tool calls made as a bot user, or by a bot as the user. Unknown: other tool
 * calls made as a person, including calls recorded before the token was.
 */
export enum ConnectionKind {
    Bot = "Bot",
    OAuth = "OAuth",
    PersonalAccessToken = "PersonalAccessToken",
    Unknown = "Unknown",
}

/**
 * Type used for cursor based pagination information in GET list responses.
 */
export interface Paging {
    /**
     * After cursor used for getting the next page (see API pagination for details).
     */
    after?: string;
    /**
     * Before cursor used for getting the previous page (see API pagination for details).
     */
    before?: string;
    /**
     * Limit used in case of offset based pagination.
     */
    limit?: number;
    /**
     * Offset used in case of offset based pagination.
     */
    offset?: number;
    /**
     * Total number of entries available to page through.
     */
    total: number;
}
