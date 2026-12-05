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
import { RJSFSchema } from '@rjsf/utils';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { AxiosError } from 'axios';
import { omit } from 'lodash';
import { ReactNode } from 'react';
import {
  ConfigSourceMode,
  SettingSource,
  SettingType,
} from '../../../../generated/system/settingsSourceResponse';
import {
  getMcpConfigWithVersion,
  getMcpTools,
  updateMcpConfigWithVersion,
} from '../../../../rest/mcpConfigAPI';
import { getSettingsSource } from '../../../../rest/settingConfigAPI';
import mcpSchema from '../../../../utils/ApplicationSchemas/McpApplication.json';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { useMcpConfiguration } from './useMcpConfiguration';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../rest/mcpConfigAPI', () => ({
  getMcpConfigWithVersion: jest.fn(),
  getMcpTools: jest.fn(),
  updateMcpConfigWithVersion: jest.fn(),
}));

jest.mock('../../../../rest/settingConfigAPI', () => ({
  getSettingsSource: jest.fn(),
  adoptDeploymentConfig: jest.fn(),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const mockGetMcpConfig = getMcpConfigWithVersion as jest.Mock;
const mockGetMcpTools = getMcpTools as jest.Mock;
const mockUpdateMcpConfig = updateMcpConfigWithVersion as jest.Mock;
const mockGetSettingsSource = getSettingsSource as jest.Mock;

const storedConfig = {
  baseUrl: 'https://om.example.com',
  allowedOrigins: ['http://localhost:3000'],
  maxResponseChars: 100000,
  readOnly: true,
  disabledTools: ['sparql_query'],
  connectionTimeoutSecs: 30,
  extensions: { distribution: { enabled: true } },
};

const mcpSource = (managedPaths: string[]): SettingSource => ({
  configType: SettingType.MCPConfiguration,
  source: ConfigSourceMode.Env,
  editable: false,
  managedPaths,
});

const renderUseMcpConfiguration = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );

  return renderHook(() => useMcpConfiguration(mcpSchema as RJSFSchema), {
    wrapper,
  });
};

describe('useMcpConfiguration', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetMcpConfig.mockResolvedValue({ data: storedConfig, version: '"g1"' });
    mockGetMcpTools.mockResolvedValue(['search_metadata', 'nlq_search']);
    mockGetSettingsSource.mockResolvedValue({ settings: [] });
    mockUpdateMcpConfig.mockImplementation(async (payload) => ({
      data: { ...storedConfig, ...payload },
      version: '"g2"',
    }));
  });

  it('loads the setting, exposes general form fields, and separates tool controls', async () => {
    const { result } = renderUseMcpConfiguration();

    expect(result.current.isFetching).toBe(true);

    await waitFor(() => expect(result.current.isFetching).toBe(false));

    expect(result.current.formConfig).toEqual({
      baseUrl: 'https://om.example.com',
      allowedOrigins: ['http://localhost:3000'],
      maxResponseChars: 100000,
    });
    expect(result.current.formSchema.properties).not.toHaveProperty('readOnly');
    expect(result.current.formSchema.properties).not.toHaveProperty(
      'disabledTools'
    );
    expect(result.current.formSchema.properties).toHaveProperty('offeredTools');
    expect(result.current.isEveryFieldManaged).toBe(false);
    expect(result.current.isToolPolicyManaged).toBe(false);
  });

  it('starts from an empty form when the setting was never written', async () => {
    mockGetMcpConfig.mockRejectedValue({
      response: { status: 404 },
    } as AxiosError);

    const { result } = renderUseMcpConfiguration();

    await waitFor(() => expect(result.current.isFetching).toBe(false));

    expect(result.current.formConfig).toEqual({});
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('reports any other load failure', async () => {
    const error = { response: { status: 500 } } as AxiosError;
    mockGetMcpConfig.mockRejectedValue(error);

    const { result } = renderUseMcpConfiguration();

    await waitFor(() => expect(result.current.isFetching).toBe(false));

    expect(showErrorToast).toHaveBeenCalledWith(error);
  });

  it('omits readOnly and disabledTools when saving general fields so server policy and extensions stay intact', async () => {
    const { result } = renderUseMcpConfiguration();
    await waitFor(() => expect(result.current.isFetching).toBe(false));

    await act(async () => {
      await result.current.saveMcpConfig({
        ...result.current.formConfig,
        allowedOrigins: ['https://app.example.com'],
      });
    });

    expect(mockUpdateMcpConfig).toHaveBeenCalledWith(
      {
        ...omit(storedConfig, ['readOnly', 'disabledTools']),
        allowedOrigins: ['https://app.example.com'],
      },
      '"g1"'
    );
    expect(result.current.formConfig.allowedOrigins).toEqual([
      'https://app.example.com',
    ]);
    expect(result.current.isSaving).toBe(false);
    expect(showSuccessToast).toHaveBeenCalledWith(
      'message.entity-saved-successfully'
    );
  });

  it('sends the version from the latest save on the next save', async () => {
    const { result } = renderUseMcpConfiguration();
    await waitFor(() => expect(result.current.isFetching).toBe(false));

    await act(async () => {
      await result.current.saveMcpConfig({
        allowedOrigins: ['https://a.example'],
      });
    });
    await act(async () => {
      await result.current.saveMcpConfig({
        allowedOrigins: ['https://b.example'],
      });
    });

    expect(mockUpdateMcpConfig).toHaveBeenLastCalledWith(
      expect.objectContaining({ allowedOrigins: ['https://b.example'] }),
      '"g2"'
    );
  });

  it('reloads the latest settings and explains why when another admin saved first', async () => {
    mockUpdateMcpConfig.mockRejectedValueOnce({ response: { status: 412 } });
    const { result } = renderUseMcpConfiguration();
    await waitFor(() => expect(result.current.isFetching).toBe(false));
    mockGetMcpConfig.mockResolvedValueOnce({
      data: { ...storedConfig, baseUrl: 'https://other-admin.example' },
      version: '"g9"',
    });

    await act(async () => {
      await result.current.saveMcpConfig({ allowedOrigins: [] });
    });

    expect(showErrorToast).toHaveBeenCalledWith(
      'message.mcp-settings-changed-by-another-user'
    );
    expect(mockGetMcpConfig).toHaveBeenCalledTimes(2);
    expect(result.current.formConfig.baseUrl).toBe(
      'https://other-admin.example'
    );
    expect(showSuccessToast).not.toHaveBeenCalled();
  });

  it('keeps the form values and reports the error when a save fails', async () => {
    const error = { response: { status: 400 } } as AxiosError;
    mockUpdateMcpConfig.mockRejectedValue(error);
    const { result } = renderUseMcpConfiguration();
    await waitFor(() => expect(result.current.isFetching).toBe(false));

    await act(async () => {
      await result.current.saveMcpConfig({ allowedOrigins: [] });
    });

    expect(showErrorToast).toHaveBeenCalledWith(error);
    expect(result.current.formConfig.allowedOrigins).toEqual([
      'http://localhost:3000',
    ]);
    expect(result.current.isSaving).toBe(false);
  });

  it('blocks saves after a failed read so hidden settings cannot be lost', async () => {
    mockGetMcpConfig.mockRejectedValue({ response: { status: 500 } });
    const { result } = renderUseMcpConfiguration();
    await waitFor(() => expect(result.current.isFetching).toBe(false));
    await act(async () => result.current.saveMcpConfig({ enabled: false }));

    expect(mockUpdateMcpConfig).not.toHaveBeenCalled();
    expect(result.current.fetchFailed).toBe(true);
  });

  it('disables fields and tool controls when the deployment manages them', async () => {
    mockGetSettingsSource.mockResolvedValue({
      settings: [mcpSource(['/allowedOrigins', '/offeredTools', '/readOnly'])],
    });

    const { result } = renderUseMcpConfiguration();

    await waitFor(() =>
      expect(result.current.formUiSchema.allowedOrigins).toEqual(
        expect.objectContaining({ 'ui:disabled': true })
      )
    );

    expect(result.current.formUiSchema.baseUrl?.['ui:disabled']).toBeFalsy();
    expect(result.current.formUiSchema.offeredTools?.['ui:disabled']).toBe(
      true
    );
    expect(result.current.isEveryFieldManaged).toBe(false);
    expect(result.current.isToolPolicyManaged).toBe(true);
  });

  it('marks the whole form managed when the deployment owns every general field', async () => {
    mockGetSettingsSource.mockResolvedValue({
      settings: [
        mcpSource([
          '/enabled',
          '/dynamicClientRegistrationEnabled',
          '/allowedRedirectHosts',
          '/allowLoopbackRedirects',
          '/allowNativeRedirects',
          '/baseUrl',
          '/allowedOrigins',
          '/maxResponseChars',
          '/offeredTools',
        ]),
      ],
    });

    const { result } = renderUseMcpConfiguration();

    await waitFor(() => expect(result.current.isEveryFieldManaged).toBe(true));
  });

  it('includes registered and saved names as options for offeredTools', async () => {
    mockGetMcpConfig.mockResolvedValue({
      data: { ...storedConfig, offeredTools: ['sparql_query'] },
    });

    const { result } = renderUseMcpConfiguration();

    await waitFor(() =>
      expect(
        (result.current.formSchema.properties?.offeredTools as RJSFSchema).items
      ).toEqual({
        type: 'string',
        enum: ['search_metadata', 'nlq_search', 'sparql_query'],
      })
    );

    expect(result.current.formConfig).toHaveProperty('offeredTools', [
      'sparql_query',
    ]);
  });

  it('falls back to typing tool names when the tool list fails to load', async () => {
    const error = { response: { status: 500 } } as AxiosError;
    mockGetMcpTools.mockRejectedValue(error);

    const { result } = renderUseMcpConfiguration();

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

    expect(result.current.formSchema.properties?.offeredTools).toEqual(
      expect.objectContaining({ items: { type: 'string' } })
    );
    expect(
      result.current.formSchema.properties?.offeredTools
    ).not.toHaveProperty('uiFieldType');
  });
});
