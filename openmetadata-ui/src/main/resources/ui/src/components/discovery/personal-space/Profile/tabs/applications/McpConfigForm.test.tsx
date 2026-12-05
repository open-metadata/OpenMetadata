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
import { act, fireEvent, screen } from '@testing-library/react';
import { App } from '../../../../../../generated/entity/applications/app';
import {
  getMcpConfigWithVersion,
  updateMcpConfigWithVersion,
} from '../../../../../../rest/mcpConfigAPI';
import { getSettingsSource } from '../../../../../../rest/settingConfigAPI';
import { renderWithQueryClient } from '../../../../../../test/unit/test-utils';
import McpToolsManagement from '../../../../../platform/settings/mcp/McpToolsManagement/McpToolsManagement';
import AppConfigForm from './AppConfigForm';
import McpConfigForm from './McpConfigForm';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../../../rest/mcpConfigAPI', () => ({
  getMcpConfigWithVersion: jest.fn(),
  getMcpToolStatuses: jest.fn().mockResolvedValue({ data: [] }),
  updateMcpConfigWithVersion: jest.fn(),
  updateMcpToolPolicy: jest.fn(),
}));

jest.mock('../../../../../../rest/settingConfigAPI', () => ({
  getSettingsSource: jest.fn(),
  adoptDeploymentConfig: jest.fn(),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock(
  '../../../../../platform/settings/mcp/McpToolsManagement/McpToolsManagement',
  () => jest.fn(() => <div data-testid="mcp-tools-management" />)
);

jest.mock('./AppConfigForm', () =>
  jest.fn(({ appData, onSave }) => (
    <button
      data-testid="app-config-form"
      onClick={() =>
        onSave({ formData: { allowedOrigins: ['https://app.example.com'] } })
      }>
      {JSON.stringify(appData.appConfiguration)}
    </button>
  ))
);

const storedConfig = {
  allowedOrigins: ['http://localhost:3000'],
  maxResponseChars: 100000,
  connectionTimeoutSecs: 30,
  offeredTools: ['search_metadata'],
  readOnly: true,
};

const renderForm = async (disabled = false) => {
  renderWithQueryClient(
    <McpConfigForm
      showHint
      appData={{ name: 'McpApplication' } as App}
      disabled={disabled}
      jsonSchema={{ type: 'object' }}
      onCancel={jest.fn()}
    />
  );
  await act(async () => undefined);
};

describe('McpConfigForm', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getMcpConfigWithVersion as jest.Mock).mockResolvedValue({
      data: storedConfig,
      version: '"g1"',
    });
    (getSettingsSource as jest.Mock).mockResolvedValue({ settings: [] });
    (updateMcpConfigWithVersion as jest.Mock).mockImplementation(
      async (payload) => ({
        data: payload,
        version: '"g2"',
      })
    );
  });

  it('renders the stored MCP settings and the MCP tools management card', async () => {
    await renderForm();

    expect(screen.getByTestId('app-config-form')).toHaveTextContent(
      JSON.stringify({
        allowedOrigins: ['http://localhost:3000'],
        maxResponseChars: 100000,
        offeredTools: ['search_metadata'],
      })
    );
    expect(screen.getByTestId('mcp-tools-management')).toBeInTheDocument();
    expect(AppConfigForm).toHaveBeenLastCalledWith(
      expect.objectContaining({ showHint: true, isReadOnly: false }),
      expect.anything()
    );
    expect(McpToolsManagement).toHaveBeenLastCalledWith(
      expect.objectContaining({
        disabled: false,
        isManaged: false,
        offeredTools: ['search_metadata'],
      }),
      expect.anything()
    );
  });

  it('locks both the form and tools card when disabled or when initial fetch fails', async () => {
    await renderForm(true);

    expect(AppConfigForm).toHaveBeenLastCalledWith(
      expect.objectContaining({ isReadOnly: true }),
      expect.anything()
    );
    expect(McpToolsManagement).toHaveBeenLastCalledWith(
      expect.objectContaining({ disabled: true }),
      expect.anything()
    );

    (getMcpConfigWithVersion as jest.Mock).mockRejectedValueOnce({
      response: { status: 500 },
    });
    await renderForm(false);

    expect(screen.getByTestId('mcp-config-retry')).toBeInTheDocument();
    expect(AppConfigForm).toHaveBeenLastCalledWith(
      expect.objectContaining({ isReadOnly: true }),
      expect.anything()
    );
  });

  it('saves to the MCP setting and keeps fields the form does not show', async () => {
    await renderForm();

    await act(async () => {
      fireEvent.click(screen.getByTestId('app-config-form'));
    });

    expect(updateMcpConfigWithVersion).toHaveBeenCalledWith(
      expect.objectContaining({
        allowedOrigins: ['https://app.example.com'],
        connectionTimeoutSecs: 30,
      }),
      '"g1"'
    );
  });
});
