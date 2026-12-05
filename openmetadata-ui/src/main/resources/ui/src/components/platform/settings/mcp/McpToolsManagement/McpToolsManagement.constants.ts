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

import { MCPToolPolicy } from '../../../../../generated/api/mcp/mcpToolPolicy';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import { McpToolPreset } from './McpToolsManagement.types';

export const PRESET_TOOL_ENABLED: Record<
  McpToolPreset,
  (tool: MCPToolStatus) => boolean
> = {
  all: () => true,
  readOnly: (tool) => Boolean(tool.readOnly),
  none: () => false,
};

export const EMPTY_TOOL_POLICY: MCPToolPolicy = {
  disabledTools: [],
  readOnly: false,
};
