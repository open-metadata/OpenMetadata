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
 * Metadata, annotations, and effective availability for a registered MCP tool.
 */
export interface MCPToolStatus {
    /**
     * Description of what the MCP tool does
     */
    description: string;
    /**
     * Whether the tool can make destructive or overwriting changes
     */
    destructive: boolean;
    /**
     * Whether the tool is currently advertised and executable under the active MCP configuration
     */
    enabled: boolean;
    /**
     * Unique MCP tool name
     */
    name: string;
    /**
     * Whether the tool is available when MCP read-only mode is enabled
     */
    readOnly: boolean;
    /**
     * Human-readable MCP tool title
     */
    title: string;
}
