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
import McpToolsConfirmDialog, {
  McpToolsConfirmDialogProps,
} from './McpToolsConfirmDialog';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const pendingChanges: MCPToolStatus[] = [
  {
    description: 'Search OpenMetadata',
    destructive: false,
    enabled: false,
    name: 'search_metadata',
    readOnly: true,
    title: 'Search Metadata',
  },
  {
    description: 'Patch an entity',
    destructive: true,
    enabled: true,
    name: 'patch_entity',
    readOnly: false,
    title: 'Patch Entity',
  },
];

const renderDialog = (props: Partial<McpToolsConfirmDialogProps> = {}) => {
  const handlers = { onClose: jest.fn(), onConfirm: jest.fn() };
  render(
    <McpToolsConfirmDialog
      isOpen
      isSaving={false}
      pendingChanges={pendingChanges}
      {...handlers}
      {...props}
    />
  );

  return handlers;
};

const rowOf = (title: string) =>
  screen.getByText(title).parentElement as HTMLElement;

describe('McpToolsConfirmDialog', () => {
  it('lists each pending tool with the state it will be saved in', () => {
    renderDialog();

    expect(
      within(rowOf('Search Metadata')).getByText('label.disabled')
    ).toBeInTheDocument();
    expect(
      within(rowOf('Patch Entity')).getByText('label.enabled')
    ).toBeInTheDocument();
  });

  it.each([
    { label: 'label.enabled', readOnlyModeChange: true },
    { label: 'label.disabled', readOnlyModeChange: false },
  ])(
    'shows read-only mode as $label when the save switches it',
    ({ label, readOnlyModeChange }) => {
      renderDialog({ readOnlyModeChange });

      const row = screen.getByTestId('mcp-tools-confirm-read-only-mode');

      expect(within(row).getByText('label.read-only-mode')).toBeInTheDocument();
      expect(within(row).getByText(label)).toBeInTheDocument();
    }
  );

  it('omits the read-only mode row when the save keeps the mode', () => {
    renderDialog();

    expect(screen.queryByTestId('mcp-tools-confirm-read-only-mode')).toBeNull();
  });

  it('confirms or cancels through the footer buttons', () => {
    const { onClose, onConfirm } = renderDialog();

    fireEvent.click(screen.getByTestId('mcp-tools-confirm-save'));
    fireEvent.click(screen.getByTestId('mcp-tools-confirm-cancel'));

    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('locks both buttons while saving', () => {
    renderDialog({ isSaving: true });

    expect(screen.getByTestId('mcp-tools-confirm-save')).toBeDisabled();
    expect(screen.getByTestId('mcp-tools-confirm-cancel')).toBeDisabled();
  });
});
