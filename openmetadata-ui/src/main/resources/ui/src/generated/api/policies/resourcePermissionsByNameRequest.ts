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
 * Request the logged in user's permissions on several entities of one resource type, by
 * fully qualified name, in one call. Replaces one `GET
 * /v1/permissions/{resource}/name/{name}` per listed row
 * (ADR:2026-12-18-bulk-entity-permissions-are-fetched-by-name-in-one-post).
 */
export interface ResourcePermissionsByNameRequest {
    /**
     * Fully qualified names of the entities. At most 100, the largest page size the UI lists
     * with; a client splits a longer list into several calls.
     */
    names: string[];
}
