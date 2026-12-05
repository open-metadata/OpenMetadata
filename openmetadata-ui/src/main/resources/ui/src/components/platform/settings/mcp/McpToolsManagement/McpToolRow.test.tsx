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

import { fireEvent, render, screen, within } from '@testing-library/react';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import McpToolRow from './McpToolRow';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const readTool: MCPToolStatus = {
  description: 'Search OpenMetadata',
  destructive: false,
  enabled: true,
  name: 'search_metadata',
  readOnly: true,
  title: 'Search Metadata',
};

const destructiveTool: MCPToolStatus = {
  description: 'Patch an entity',
  destructive: true,
  enabled: false,
  name: 'patch_entity',
  readOnly: false,
  title: 'Patch Entity',
};

describe('McpToolRow', () => {
  it('labels a read-only tool and shows no destructive badge', () => {
    render(
      <McpToolRow isDisabled={false} tool={readTool} onToggle={jest.fn()} />
    );

    const row = screen.getByTestId('mcp-tool-search_metadata');

    expect(within(row).getByText('label.read-only')).toBeInTheDocument();
    expect(within(row).queryByText('label.destructive')).toBeNull();
    expect(within(row).getByText('search_metadata')).toBeInTheDocument();
    expect(
      screen.getByRole('switch', { name: 'Search Metadata' })
    ).toBeChecked();
  });

  it('labels a destructive write tool and reports the toggled state', () => {
    const onToggle = jest.fn();
    render(
      <McpToolRow
        isDisabled={false}
        tool={destructiveTool}
        onToggle={onToggle}
      />
    );

    const row = screen.getByTestId('mcp-tool-patch_entity');

    expect(within(row).getByText('label.write')).toBeInTheDocument();
    expect(within(row).getByText('label.destructive')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));

    expect(onToggle).toHaveBeenCalledWith('patch_entity', true);
  });

  it('disables the toggle while the panel is locked', () => {
    render(<McpToolRow isDisabled tool={readTool} onToggle={jest.fn()} />);

    expect(
      screen.getByRole('switch', { name: 'Search Metadata' })
    ).toBeDisabled();
  });
});
