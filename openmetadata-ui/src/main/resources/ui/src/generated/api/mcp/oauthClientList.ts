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
 * One page of registered MCP OAuth clients, ordered by client ID. `paging.total` counts
 * every client; `paging.after` is the plain client ID to pass back as `after`, set only
 * when another page follows.
 */
export interface OauthClientList {
    data:    OauthClient[];
    paging?: Paging;
}

/**
 * Administrative MCP OAuth client inventory. Never includes client secrets or tokens.
 */
export interface OauthClient {
    /**
     * Number of stored access tokens that have not expired at the time of this inventory query.
     */
    activeAccessTokens?: number;
    /**
     * Number of stored refresh tokens that are neither expired nor revoked at the time of this
     * inventory query.
     */
    activeRefreshTokens?: number;
    clientId?:            string;
    clientName?:          string;
    issuedAt?:            number;
    redirectUris?:        string[];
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
