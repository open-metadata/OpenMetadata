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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { ReactElement, useCallback, useState } from 'react';
import { OperationPermission } from '../../../../../../context/PermissionProvider/PermissionProvider.interface';
import {
  App,
  ScheduleType,
} from '../../../../../../generated/entity/applications/app';
import {
  getApplicationByName,
  patchApplication,
  restoreApp,
  uninstallApp,
} from '../../../../../../rest/applicationAPI';
import { getDerivedPermissionFlags } from '../../../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../../../utils/PermissionsUtils';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import McpClientsTable from '../../../../../platform/settings/mcp/McpClientsTable/McpClientsTable';
import McpConnectionsTable from '../../../../../platform/settings/mcp/McpConnectionsTable/McpConnectionsTable';
import applicationsClassBase from '../../../../../Settings/Applications/AppDetails/ApplicationsClassBase';
import AppSchedule from '../../../../../Settings/Applications/AppSchedule/AppSchedule.component';
import type { AppConfigFormProps } from './AppConfigForm';
import AppDetail from './AppDetail';
import type { ApplicationsHeader } from './Applications.types';

jest.mock('react-i18next', () => {
  const t = (key: string) => key;

  return { useTranslation: () => ({ t }) };
});

jest.mock('../../../../../../utils/i18next/LocalUtil', () => ({
  __esModule: true,
  default: { t: (key: string) => key },
  t: (key: string) => key,
}));

jest.mock('../../../../../../rest/applicationAPI', () => ({
  configureApp: jest.fn(),
  deployApp: jest.fn(),
  getApplicationByName: jest.fn(),
  patchApplication: jest.fn(),
  restoreApp: jest.fn(),
  triggerOnDemandApp: jest.fn(),
  uninstallApp: jest.fn(),
}));

let mockPlugins: { name: string; getAppDetails?: () => () => JSX.Element }[] =
  [];

jest.mock(
  '../../../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({ plugins: mockPlugins }),
  })
);

const mockUseEntityPermissions = jest.fn();

jest.mock(
  '../../../../../../hooks/useEntityPermissions/useEntityPermissions',
  () => ({
    useEntityPermissions: (...args: unknown[]) =>
      mockUseEntityPermissions(...args),
  })
);

const setPermissions = (permissions: Partial<OperationPermission>) =>
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading: false,
    error: null,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(
      { ...DEFAULT_ENTITY_PERMISSION, ...permissions },
      false
    ),
  });

let mockIsAdminUser = true;
const mockSetHash = jest.fn();
let mockInitialHashParams: Record<string, string> = {};

jest.mock('../../../../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: mockIsAdminUser }),
}));

jest.mock('../../../../../../hooks/useSettingsHash', () => ({
  // The selected tab lives in the hash params, so the stand-in keeps them in state.
  useSettingsHash: () => {
    const { useCallback, useState } = jest.requireActual('react');
    const [params, setParams] = useState(mockInitialHashParams);
    // Stable, as the real hook's is: the header effect depends on it.
    const updateParams = useCallback(
      (next: Record<string, string>) =>
        setParams((previous: Record<string, string>) => ({
          ...previous,
          ...next,
        })),
      []
    );

    return {
      state: { tab: 'apps', subPath: '', params },
      setHash: mockSetHash,
      updateParams,
    };
  },
  useHashPagingParams: () => ({
    page: 1,
    resolvedPageSize: 25,
    savePageSize: jest.fn(),
    setPage: jest.fn(),
  }),
}));

const mockGetResourceLimit = jest.fn().mockResolvedValue(undefined);
jest.mock('../../../../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: () => ({ getResourceLimit: mockGetResourceLimit }),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock(
  '../../../../../Settings/Services/AddIngestion/Steps/ScheduleInterval',
  () =>
    jest.fn(({ onChange }: { onChange: (cron: string) => void }) => (
      <button onClick={() => onChange('0 12 * * *')}>Change schedule</button>
    ))
);

jest.mock(
  '../../../../../Settings/Applications/AppSchedule/AppSchedule.component',
  () => jest.fn(() => <div data-testid="app-schedule" />)
);
jest.mock(
  '../../../../../Settings/Applications/AppRunsHistory/AppRunsHistory.component',
  () => jest.fn(() => <div data-testid="app-runs-history" />)
);
jest.mock(
  '../../../../../Settings/Applications/AppLiveIndexing/AppLiveIndexing.component',
  () => jest.fn(() => <div data-testid="app-live-indexing" />)
);
jest.mock('./McpConfigForm', () =>
  jest.fn(() => <div data-testid="mcp-config" />)
);
jest.mock(
  '../../../../../platform/settings/mcp/McpConnectionsTable/McpConnectionsTable',
  () => jest.fn(() => <div data-testid="mcp-connections" />)
);
jest.mock(
  '../../../../../platform/settings/mcp/McpClientsTable/McpClientsTable',
  () => jest.fn(() => <div data-testid="mcp-clients" />)
);

const baseApp = {
  id: 'app-1',
  name: 'DataInsightsApplication',
  fullyQualifiedName: 'DataInsightsApplication',
  displayName: 'Data Insights',
  developer: 'Collate Inc.',
  developerUrl: 'https://www.getcollate.io',
  scheduleType: ScheduleType.ScheduledOrManual,
  allowConfiguration: true,
  appConfiguration: { batchSize: 10 },
  updatedAt: Date.now(),
} as unknown as App;

const onNavigate = jest.fn();
const onHeaderChange = jest.fn();

// The tab strip lives in the modal header, so render it next to the panel.
const DetailWithHeaderTabs = ({ fqn }: { fqn: string }) => {
  const [header, setHeader] = useState<ApplicationsHeader>();
  const handleHeaderChange = useCallback((next: ApplicationsHeader) => {
    onHeaderChange(next);
    setHeader(next);
  }, []);

  return (
    <>
      {header?.tabs}
      <AppDetail
        fqn={fqn}
        onHeaderChange={handleHeaderChange}
        onNavigate={onNavigate}
      />
    </>
  );
};

const renderDetail = async (app: Partial<App> = {}) => {
  (getApplicationByName as jest.Mock).mockResolvedValue({
    ...baseApp,
    ...app,
  });
  const result = render(
    <DetailWithHeaderTabs
      fqn={app.fullyQualifiedName ?? baseApp.fullyQualifiedName ?? ''}
    />
  );
  await act(async () => undefined);

  return result;
};

const lastHeader = (): ApplicationsHeader =>
  onHeaderChange.mock.calls.at(-1)[0];

const tabNames = () => screen.getAllByRole('tab').map((tab) => tab.textContent);

describe('AppDetail', () => {
  beforeEach(() => {
    mockIsAdminUser = true;
    mockInitialHashParams = {};
    jest.clearAllMocks();
    setPermissions({
      EditAll: true,
      Delete: true,
      Trigger: true,
      Deploy: true,
    });
    jest.spyOn(applicationsClassBase, 'importSchema').mockResolvedValue({
      type: 'object',
      properties: { batchSize: { type: 'number' } },
    });
    jest
      .spyOn(applicationsClassBase, 'getModalAppConfigurationComponent')
      .mockReturnValue(() => <div data-testid="config-form" />);
    mockPlugins = [];
  });

  it('shows schedule, configuration and runs tabs with core-ui only', async () => {
    const { container } = await renderDetail();

    expect(tabNames()).toEqual([
      'label.schedule',
      'label.configuration',
      'label.recent-run-plural',
    ]);
    expect(screen.getByTestId('app-schedule')).toBeInTheDocument();
    expect(container.querySelector('[class*="ant-"]')).toBeNull();
  });

  it('shows the not-found placeholder when the app does not exist', async () => {
    (getApplicationByName as jest.Mock).mockRejectedValue(new Error('404'));
    render(
      <AppDetail
        fqn="Missing"
        onHeaderChange={onHeaderChange}
        onNavigate={onNavigate}
      />
    );
    await act(async () => undefined);

    expect(screen.getByTestId('app-not-found')).toHaveTextContent('Missing');
  });

  it('adds the live indexing tab for search indexing only', async () => {
    await renderDetail({
      name: 'SearchIndexingApplication',
      fullyQualifiedName: 'SearchIndexingApplication',
    });

    expect(tabNames()).toContain('label.live-indexing');
  });

  it('drops schedule and runs tabs for apps without a schedule', async () => {
    await renderDetail({ scheduleType: ScheduleType.NoSchedule });

    expect(tabNames()).toEqual(['label.configuration']);
  });

  it('uses the MCP form for the MCP app', async () => {
    await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
    });

    expect(screen.getByTestId('mcp-config')).toBeInTheDocument();
  });

  it('adds the MCP connections and registered clients tabs for the MCP app', async () => {
    await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
    });

    expect(tabNames()).toEqual([
      'label.configuration',
      'label.connection-plural',
      'label.mcp-registered-clients',
    ]);

    fireEvent.click(
      screen.getByRole('tab', { name: 'label.connection-plural' })
    );

    expect(await screen.findByTestId('mcp-connections')).toBeInTheDocument();

    fireEvent.click(
      screen.getByRole('tab', { name: 'label.mcp-registered-clients' })
    );

    expect(await screen.findByTestId('mcp-clients')).toBeInTheDocument();
    expect(McpClientsTable).toHaveBeenLastCalledWith(
      { variant: 'muted' },
      expect.anything()
    );
  });

  it('opens the tab kept in the hash, and the first tab for one the app does not have', async () => {
    mockInitialHashParams = { appTab: 'mcp-connections' };
    const { unmount } = await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
    });

    expect(
      screen.getByRole('tab', { name: 'label.connection-plural' })
    ).toHaveAttribute('aria-selected', 'true');

    unmount();
    mockInitialHashParams = { appTab: 'mcp-connections' };
    await renderDetail();

    expect(screen.getByRole('tab', { name: 'label.schedule' })).toHaveAttribute(
      'aria-selected',
      'true'
    );
  });

  it('opens a bot from the connections tab inside the settings modal', async () => {
    await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
    });
    fireEvent.click(
      screen.getByRole('tab', { name: 'label.connection-plural' })
    );
    await screen.findByTestId('mcp-connections');
    const { variant, onOpenBot } = jest.mocked(McpConnectionsTable).mock
      .lastCall?.[0] as { variant: string; onOpenBot: (name: string) => void };

    expect(variant).toBe('muted');

    onOpenBot('my bot');

    // Opening a view pushes, so Back returns to the MCP app.
    expect(mockSetHash).toHaveBeenCalledWith('bots', 'my%20bot', undefined, {
      push: true,
    });
  });

  it('keeps the MCP connections and clients tabs while MCP is turned off', async () => {
    await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
      enabled: false,
    });

    expect(tabNames()).toEqual(
      expect.arrayContaining([
        'label.connection-plural',
        'label.mcp-registered-clients',
      ])
    );
  });

  it('hides the MCP connections and clients tabs from a non-admin', async () => {
    mockIsAdminUser = false;
    await renderDetail({
      name: 'McpApplication',
      fullyQualifiedName: 'McpApplication',
      scheduleType: ScheduleType.NoSchedule,
    });

    expect(
      screen.queryByRole('tab', { name: 'label.connection-plural' })
    ).not.toBeInTheDocument();
    expect(
      screen.queryByRole('tab', { name: 'label.mcp-registered-clients' })
    ).not.toBeInTheDocument();
  });

  it('lets an installed app plugin replace the tabs, as on the legacy page', async () => {
    mockPlugins = [
      {
        name: 'DataInsightsApplication',
        getAppDetails: () => () => <div data-testid="plugin-details" />,
      },
    ];
    await renderDetail();

    expect(screen.getByTestId('plugin-details')).toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
  });

  it('shows installed, developer and website details in the header', async () => {
    await renderDetail();
    render(lastHeader().meta as ReactElement);

    expect(screen.getByTestId('app-meta')).toHaveTextContent('label.installed');
    expect(screen.getByTestId('app-meta')).toHaveTextContent(
      'label.developed-by-developer'
    );
    expect(screen.getByTestId('developer-website')).toHaveAttribute(
      'href',
      'https://www.getcollate.io'
    );
    // Same icon-to-text gap as the other meta items.
    expect(screen.getByTestId('developer-website')).toHaveClass('tw:gap-1');
    expect(screen.getByTestId('developer-website')).not.toHaveClass('tw:gap-0');
  });

  it('shows the hint toggle only on the configuration tab', async () => {
    await renderDetail();
    const { unmount } = render(lastHeader().actions as ReactElement);

    expect(screen.queryByTestId('show-hint-toggle')).not.toBeInTheDocument();

    unmount();
    fireEvent.click(screen.getByRole('tab', { name: 'label.configuration' }));
    render(lastHeader().actions as ReactElement);

    expect(screen.getByTestId('show-hint-toggle')).toBeInTheDocument();
  });

  it('offers Disable and Uninstall for an active app', async () => {
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));

    expect(
      screen.getByRole('menuitem', { name: 'label.disable' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('menuitem', { name: 'label.uninstall' })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('menuitem', { name: 'label.restore' })
    ).not.toBeInTheDocument();
  });

  it('offers Restore for a disabled app and hides Uninstall for system apps', async () => {
    await renderDetail({ deleted: true, system: true });
    render(lastHeader().titleSuffix as ReactElement);

    expect(screen.getByTestId('runtime-disabled-badge')).toBeInTheDocument();
    expect(tabNames()).not.toContain('label.recent-run-plural');

    render(lastHeader().actions as ReactElement);
    fireEvent.click(screen.getByTestId('manage-button'));

    expect(
      screen.getByRole('menuitem', { name: 'label.restore' })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('menuitem', { name: 'label.uninstall' })
    ).not.toBeInTheDocument();
  });

  it('uninstalls after confirmation and returns to the list', async () => {
    (uninstallApp as jest.Mock).mockResolvedValue({});
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));
    fireEvent.click(screen.getByRole('menuitem', { name: 'label.uninstall' }));

    expect(screen.getByTestId('app-action-confirm')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('app-action-confirm-confirm'));
    });

    expect(uninstallApp).toHaveBeenCalledWith('DataInsightsApplication', true);
    expect(mockGetResourceLimit).toHaveBeenCalledWith('app', true, true);
    expect(onNavigate).toHaveBeenCalledWith(
      { type: 'list' },
      { replace: true }
    );
  });

  it('treats the uninstall as done when only the usage-count refresh fails', async () => {
    (uninstallApp as jest.Mock).mockResolvedValue({});
    mockGetResourceLimit.mockRejectedValueOnce(new Error('limits down'));
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));
    fireEvent.click(screen.getByRole('menuitem', { name: 'label.uninstall' }));
    await act(async () => {
      fireEvent.click(screen.getByTestId('app-action-confirm-confirm'));
    });

    expect(uninstallApp).toHaveBeenCalledTimes(1);
    expect(showErrorToast).not.toHaveBeenCalled();
    expect(onNavigate).toHaveBeenCalledWith(
      { type: 'list' },
      { replace: true }
    );
  });

  it('keeps the confirmation open when uninstall fails', async () => {
    (uninstallApp as jest.Mock).mockRejectedValue(new Error('boom'));
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));
    fireEvent.click(screen.getByRole('menuitem', { name: 'label.uninstall' }));
    await act(async () => {
      fireEvent.click(screen.getByTestId('app-action-confirm-confirm'));
    });

    expect(screen.getByTestId('app-action-confirm')).toBeInTheDocument();
    expect(onNavigate).not.toHaveBeenCalled();
  });

  it('does nothing when the confirmation is cancelled', async () => {
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));
    fireEvent.click(screen.getByRole('menuitem', { name: 'label.disable' }));
    fireEvent.click(screen.getByTestId('app-action-confirm-cancel'));

    await waitFor(() =>
      expect(screen.queryByTestId('app-action-confirm')).not.toBeInTheDocument()
    );

    expect(uninstallApp).not.toHaveBeenCalled();
  });

  it('restores a disabled app after confirmation', async () => {
    (restoreApp as jest.Mock).mockResolvedValue({});
    await renderDetail({ deleted: true });
    render(lastHeader().actions as ReactElement);

    fireEvent.click(screen.getByTestId('manage-button'));
    fireEvent.click(screen.getByRole('menuitem', { name: 'label.restore' }));

    expect(screen.getByTestId('app-action-confirm-confirm')).toHaveTextContent(
      'label.restore'
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('app-action-confirm-confirm'));
    });

    expect(restoreApp).toHaveBeenCalledWith('app-1');
    expect(onNavigate).toHaveBeenCalledWith(
      { type: 'list' },
      { replace: false }
    );
  });

  it('hides the three-dot menu without delete permission', async () => {
    setPermissions({ EditAll: true });
    await renderDetail();
    render(lastHeader().actions as ReactElement);

    expect(screen.queryByTestId('manage-button')).not.toBeInTheDocument();
  });

  it('passes schedule permissions and makes config read-only without edit access', async () => {
    setPermissions({ ViewAll: true });
    const configForm = jest.fn(() => <div data-testid="config-form" />);
    jest
      .spyOn(applicationsClassBase, 'getModalAppConfigurationComponent')
      .mockReturnValue(configForm);
    await renderDetail();

    expect(AppSchedule).toHaveBeenLastCalledWith(
      expect.objectContaining({
        canEdit: false,
        canTrigger: false,
        canDeploy: false,
      }),
      expect.anything()
    );

    fireEvent.click(screen.getByRole('tab', { name: 'label.configuration' }));

    expect(configForm).toHaveBeenLastCalledWith(
      expect.objectContaining({ isReadOnly: true }),
      expect.anything()
    );
  });

  it('returns to the applications list when the configuration is cancelled', async () => {
    const configForm = jest.fn(() => <div data-testid="config-form" />);
    jest
      .spyOn(applicationsClassBase, 'getModalAppConfigurationComponent')
      .mockReturnValue(configForm);
    await renderDetail();

    fireEvent.click(screen.getByRole('tab', { name: 'label.configuration' }));
    act(() => {
      (
        configForm.mock.calls.at(-1) as unknown as [AppConfigFormProps]
      )[0].onCancel?.();
    });

    expect(onNavigate).toHaveBeenCalledWith({ type: 'list' });
  });

  it('opens a run configuration as a sub-page and returns to the tabs', async () => {
    const configForm = jest.fn(() => <div data-testid="config-form" />);
    jest
      .spyOn(applicationsClassBase, 'getModalAppConfigurationComponent')
      .mockReturnValue(configForm);
    await renderDetail();

    const { onViewRunConfig } = (AppSchedule as jest.Mock).mock.calls[0][0];

    act(() => {
      onViewRunConfig({ id: 'run-1', config: { batchSize: 99 } });
    });

    expect(screen.getByTestId('config-form')).toBeInTheDocument();
    expect(screen.queryByTestId('app-schedule')).not.toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
    expect(configForm).toHaveBeenLastCalledWith(
      expect.objectContaining({
        isReadOnly: true,
        appData: expect.objectContaining({
          appConfiguration: { batchSize: 99 },
        }),
      }),
      expect.anything()
    );
    expect(lastHeader().subPage?.label).toBe('label.entity-configuration');

    // The app crumb in the breadcrumb is the way back.
    act(() => {
      lastHeader().subPage?.onBack();
    });

    expect(screen.getByTestId('app-schedule')).toBeInTheDocument();
    expect(lastHeader().subPage).toBeUndefined();
  });

  it('edits the schedule as a sub-page and returns to the tabs after saving', async () => {
    (patchApplication as jest.Mock).mockResolvedValue(baseApp);
    await renderDetail();

    act(() => {
      (AppSchedule as jest.Mock).mock.calls.at(-1)[0].onEditSchedule();
    });

    expect(screen.getByTestId('update-schedule-form')).toBeInTheDocument();
    expect(screen.queryByTestId('app-schedule')).not.toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
    expect(lastHeader().subPage?.label).toBe('label.update-entity');

    fireEvent.click(screen.getByText('Change schedule'));
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    expect(patchApplication).toHaveBeenCalledWith(
      'app-1',
      expect.arrayContaining([
        expect.objectContaining({
          path: '/appSchedule',
          value: expect.objectContaining({ cronExpression: '0 12 * * *' }),
        }),
      ])
    );
    expect(screen.getByTestId('app-schedule')).toBeInTheDocument();
    expect(lastHeader().subPage).toBeUndefined();
  });

  it('leaves the schedule sub-page on cancel without saving', async () => {
    await renderDetail();

    act(() => {
      (AppSchedule as jest.Mock).mock.calls.at(-1)[0].onEditSchedule();
    });
    fireEvent.click(screen.getByTestId('cancel-button'));

    expect(patchApplication).not.toHaveBeenCalled();
    expect(screen.getByTestId('app-schedule')).toBeInTheDocument();
  });

  it('shows an empty configuration state when the schema has no properties', async () => {
    jest.spyOn(applicationsClassBase, 'importSchema').mockResolvedValue({
      type: 'object',
      description: 'Nothing to configure',
      properties: {},
    });
    await renderDetail();

    fireEvent.click(screen.getByRole('tab', { name: 'label.configuration' }));

    expect(screen.getByTestId('app-config-empty')).toHaveTextContent(
      'label.no-entity'
    );
    // The schema's description is untranslated backend text, so it is not shown.
    expect(screen.queryByText('Nothing to configure')).not.toBeInTheDocument();
    expect(screen.queryByTestId('config-form')).not.toBeInTheDocument();
  });

  it('shows an empty state with the reason when the app has no schema and no tabs', async () => {
    jest
      .spyOn(applicationsClassBase, 'importSchema')
      .mockRejectedValue(new Error('missing'));
    await renderDetail({ scheduleType: ScheduleType.NoSchedule });

    expect(screen.getByTestId('app-detail-empty')).toBeInTheDocument();
    expect(
      screen.getByText('server.no-application-schema-found')
    ).toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
    expect(showErrorToast).not.toHaveBeenCalled();
  });
});
