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

import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import {
  applyToolPreset,
  deriveMcpToolPolicy,
  getPendingToolChanges,
  getReadOnlyModeChange,
  mergePendingToolChanges,
} from './McpToolsManagement.utils';

const CATALOG: MCPToolStatus[] = [
  {
    description: 'Search metadata',
    destructive: false,
    enabled: true,
    name: 'search_metadata',
    readOnly: true,
    title: 'Search Metadata',
  },
  {
    description: 'Semantic search',
    destructive: false,
    enabled: true,
    name: 'semantic_search',
    readOnly: true,
    title: 'Semantic Search',
  },
  {
    description: 'Patch entity',
    destructive: true,
    enabled: true,
    name: 'patch_entity',
    readOnly: false,
    title: 'Patch Entity',
  },
];

describe('McpToolsManagement.utils', () => {
  it('derives readOnly=false and empty disabledTools when every tool is enabled', () => {
    expect(deriveMcpToolPolicy(applyToolPreset(CATALOG, 'all'))).toEqual({
      disabledTools: [],
      readOnly: false,
    });
  });

  it('derives readOnly=true and empty disabledTools for the readOnly preset', () => {
    expect(deriveMcpToolPolicy(applyToolPreset(CATALOG, 'readOnly'))).toEqual({
      disabledTools: [],
      readOnly: true,
    });
  });

  it('keeps readOnly=true and lists disabled read tools when a read tool is turned off', () => {
    const readOnlyMinusSemantic = applyToolPreset(CATALOG, 'readOnly').map(
      (tool) =>
        tool.name === 'semantic_search' ? { ...tool, enabled: false } : tool
    );

    expect(deriveMcpToolPolicy(readOnlyMinusSemantic)).toEqual({
      disabledTools: ['semantic_search'],
      readOnly: true,
    });
  });

  it('derives readOnly=false and lists disabled read tools when a write tool stays enabled', () => {
    const writeOnly = CATALOG.map((tool) => ({
      ...tool,
      enabled: !tool.readOnly,
    }));

    expect(deriveMcpToolPolicy(writeOnly)).toEqual({
      disabledTools: ['search_metadata', 'semantic_search'],
      readOnly: false,
    });
  });

  it('disables every tool and enables readOnly protection for the none preset', () => {
    expect(deriveMcpToolPolicy(applyToolPreset(CATALOG, 'none'))).toEqual({
      disabledTools: ['patch_entity', 'search_metadata', 'semantic_search'],
      readOnly: true,
    });
  });

  it('preserves unknown disabled tool names from other distributions or withheld capabilities', () => {
    expect(
      deriveMcpToolPolicy(applyToolPreset(CATALOG, 'readOnly'), [
        'sparql_query',
        'patch_entity',
      ])
    ).toEqual({
      disabledTools: ['sparql_query'],
      readOnly: true,
    });
  });

  it('computes pending changes against the saved baseline', () => {
    const draft = applyToolPreset(CATALOG, 'readOnly');

    expect(getPendingToolChanges(draft, CATALOG)).toEqual([
      expect.objectContaining({ enabled: false, name: 'patch_entity' }),
    ]);
  });

  it('re-applies pending toggles on top of refetched statuses and drops vanished tools', () => {
    const saved = CATALOG;
    const draft = CATALOG.map((tool) =>
      tool.name === 'patch_entity' ? { ...tool, enabled: false } : tool
    );
    const fetched = CATALOG.filter(
      (tool) => tool.name !== 'semantic_search'
    ).map((tool) =>
      tool.name === 'search_metadata' ? { ...tool, enabled: false } : tool
    );

    expect(mergePendingToolChanges(fetched, draft, saved)).toEqual([
      expect.objectContaining({ enabled: false, name: 'search_metadata' }),
      expect.objectContaining({ enabled: false, name: 'patch_entity' }),
    ]);
    expect(mergePendingToolChanges(fetched, [], [])).toEqual(fetched);
  });

  it('reports a read-only mode change only when a pending save flips it', () => {
    const pending = [CATALOG[2]];

    expect(
      getReadOnlyModeChange(
        pending,
        { disabledTools: [], readOnly: true },
        false
      )
    ).toBe(true);
    expect(
      getReadOnlyModeChange(
        pending,
        { disabledTools: [], readOnly: false },
        true
      )
    ).toBe(false);
    expect(
      getReadOnlyModeChange(
        pending,
        { disabledTools: [], readOnly: true },
        true
      )
    ).toBeUndefined();
    expect(
      getReadOnlyModeChange([], { disabledTools: [], readOnly: true }, false)
    ).toBeUndefined();
  });
});
