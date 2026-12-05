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

import { uniq } from 'lodash';
import { MCPToolPolicy } from '../../../../../generated/api/mcp/mcpToolPolicy';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import { PRESET_TOOL_ENABLED } from './McpToolsManagement.constants';
import { McpToolPreset } from './McpToolsManagement.types';

export const applyToolPreset = (
  tools: MCPToolStatus[],
  preset: McpToolPreset
): MCPToolStatus[] =>
  tools.map((tool) => ({
    ...tool,
    enabled: PRESET_TOOL_ENABLED[preset](tool),
  }));

export const getPendingToolChanges = (
  tools: MCPToolStatus[],
  savedTools: MCPToolStatus[]
): MCPToolStatus[] =>
  tools.filter((tool) => {
    const savedTool = savedTools.find((item) => item.name === tool.name);

    return Boolean(savedTool?.enabled) !== tool.enabled;
  });

/**
 * Re-applies the admin's unsaved toggles on top of freshly fetched statuses, so a refetch (after
 * the allowlist changes, or after a 412 because someone else saved) keeps their pending edits while
 * every other tool shows the latest saved state.
 */
export const mergePendingToolChanges = (
  fetchedTools: MCPToolStatus[],
  draftTools: MCPToolStatus[],
  savedTools: MCPToolStatus[]
): MCPToolStatus[] =>
  fetchedTools.map((tool) => {
    const draftTool = draftTools.find((item) => item.name === tool.name);
    const savedTool = savedTools.find((item) => item.name === tool.name);
    const hasPendingChange =
      draftTool !== undefined &&
      savedTool !== undefined &&
      draftTool.enabled !== savedTool.enabled;

    return hasPendingChange ? { ...tool, enabled: draftTool.enabled } : tool;
  });

/**
 * Translates the admin's per-tool toggle draft into the `readOnly` + `disabledTools` denylist
 * contract (ADR:2026-11-04-mcp-read-only-mode-hides-write-tools and
 * ADR:2026-11-05-mcp-admins-can-disable-single-tools), while keeping any disabled tool names from
 * another distribution or withheld capability (e.g. RDF tools when RDF is off) intact.
 */
export const deriveMcpToolPolicy = (
  tools: MCPToolStatus[],
  savedDisabledTools: string[] = []
): MCPToolPolicy => {
  const registeredNames = new Set(tools.map((tool) => tool.name));
  const unknownDisabled = savedDisabledTools.filter(
    (name) => !registeredNames.has(name)
  );

  if (tools.length === 0) {
    return {
      disabledTools: uniq(unknownDisabled).sort(),
      readOnly: false,
    };
  }

  const hasEnabledWriteTool = tools.some(
    (tool) => !tool.readOnly && tool.enabled
  );
  const isEveryToolEnabled = tools.every((tool) => tool.enabled);

  if (hasEnabledWriteTool || isEveryToolEnabled) {
    const disabledNames = tools
      .filter((tool) => !tool.enabled)
      .map((tool) => tool.name);

    return {
      disabledTools: uniq([...disabledNames, ...unknownDisabled]).sort(),
      readOnly: false,
    };
  }

  const hasEnabledReadOnlyTool = tools.some((tool) => tool.enabled);
  const disabledNames = hasEnabledReadOnlyTool
    ? tools
        .filter((tool) => tool.readOnly && !tool.enabled)
        .map((tool) => tool.name)
    : tools.map((tool) => tool.name);

  return {
    disabledTools: uniq([...disabledNames, ...unknownDisabled]).sort(),
    readOnly: true,
  };
};

/**
 * The server-wide read-only mode a save switches to, or undefined when it keeps the saved mode.
 * Read-only mode is inferred from the toggles, so the confirmation dialog states it explicitly.
 */
export const getReadOnlyModeChange = (
  pendingChanges: MCPToolStatus[],
  draftPolicy: MCPToolPolicy,
  savedReadOnly: boolean
): boolean | undefined =>
  pendingChanges.length > 0 && draftPolicy.readOnly !== savedReadOnly
    ? draftPolicy.readOnly
    : undefined;
