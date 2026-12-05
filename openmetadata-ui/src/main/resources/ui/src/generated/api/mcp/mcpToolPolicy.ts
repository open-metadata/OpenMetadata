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
 * Administrative request and response payload for updating MCP tool availability controls.
 */
export interface MCPToolPolicy {
    /**
     * Names of individual MCP tools disabled for every caller including admins. When omitted,
     * the stored list is kept.
     */
    disabledTools?: string[];
    /**
     * When true, withhold all MCP tools that create or modify metadata for every caller
     * including admins.
     */
    readOnly: boolean;
}
