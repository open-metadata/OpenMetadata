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
 * Where roles and policies are enforced when metadata is returned, so users and bots
 * receive only the assets they can view.
 */
export interface RbacPreferences {
    /**
     * One toggle per surface that returns metadata. A surface left out is not enforced.
     */
    policyEnforcement?: PolicyEnforcement;
}

/**
 * One toggle per surface that returns metadata. A surface left out is not enforced.
 */
export interface PolicyEnforcement {
    /**
     * Hide knowledge graph nodes and relationships the caller is not allowed to view, by
     * pushing the caller's policies down to Fuseki.
     */
    knowledgeGraph?: PolicyEnforcementToggle;
    /**
     * Filter list endpoints (GET /api/v1/tables, /dashboards, ...) in SQL compiled from the
     * caller's policies. When off, each listed row is checked one at a time after the query.
     */
    listApis?: PolicyEnforcementToggle;
    /**
     * Filter search results, autocomplete and Explore by the caller's roles and policies
     * (/api/v1/search/query, /api/v1/search/suggest).
     */
    search?: PolicyEnforcementToggle;
}

/**
 * Hide knowledge graph nodes and relationships the caller is not allowed to view, by
 * pushing the caller's policies down to Fuseki.
 *
 * Whether roles and policies are enforced on one surface.
 *
 * Filter list endpoints (GET /api/v1/tables, /dashboards, ...) in SQL compiled from the
 * caller's policies. When off, each listed row is checked one at a time after the query.
 *
 * Filter search results, autocomplete and Explore by the caller's roles and policies
 * (/api/v1/search/query, /api/v1/search/suggest).
 */
export interface PolicyEnforcementToggle {
    /**
     * Enforce the caller's roles and policies on this surface.
     */
    enabled: boolean;
}
