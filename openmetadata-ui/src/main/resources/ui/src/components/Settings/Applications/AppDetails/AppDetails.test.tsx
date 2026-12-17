/*
 *  Copyright 2024 Collate.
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
  waitForElementToBeRemoved,
  within,
} from '@testing-library/react';
import { GlobalSettingOptions } from '../../../../constants/GlobalSettings.constants';
import { mockApplicationData } from '../../../../mocks/rests/applicationAPI.mock';
import AppDetails from './AppDetails.component';

jest.mock('../../../../constants/constants', () => ({
  DE_ACTIVE_COLOR: '#fefefe',
  MCP_APPLICATION_NAME: 'McpApplication',
}));

const mockIsAdminUser = jest.fn().mockReturnValue(true);

jest.mock('../../../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockImplementation(() => ({
    isAdminUser: mockIsAdminUser(),
  })),
}));

jest.mock(
  '../../../platform/settings/mcp/McpClientsTable/McpClientsTable',
  () => jest.fn().mockReturnValue(<div>MockMcpClientsTable</div>)
);

jest.mock(
  '../../../platform/settings/mcp/McpConnectionsTable/McpConnectionsTable',
  () => jest.fn().mockReturnValue(<div>MockMcpConnectionsTable</div>)
);

jest.mock('../McpApplicationConfiguration/McpApplicationConfiguration', () =>
  jest.fn().mockReturnValue(<div>MockMcpApplicationConfiguration</div>)
);

jest.mock('../../../common/Loader/Loader', () =>
  jest.fn().mockReturnValue(<div>Loader</div>)
);

jest.mock('../../../PageLayoutV1/PageLayoutV1', () =>
  jest.fn().mockImplementation(({ children }) => <div>{children}</div>)
);

jest.mock('../../../common/TabsLabel/TabsLabel.component', () =>
  jest.fn().mockImplementation(({ name }) => <span>{name}</span>)
);

jest.mock('../../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'mockFQN' }),
}));

jest.mock('../ApplicationsProvider/ApplicationsProvider', () => ({
  useApplicationsProvider: () => ({ applications: [], plugins: [] }),
}));

const mockDeployApp = jest.fn();
const mockRestoreApp = jest.fn();
const mockTriggerOnDemandApp = jest.fn();
const mockUninstallApp = jest.fn();
const mockShowErrorToast = jest.fn();
const mockShowSuccessToast = jest.fn();
const mockNavigate = jest.fn();
const mockPatchApplication = jest
  .fn()
  .mockImplementation(() => Promise.resolve(mockApplicationData));
const mockGetApplicationByName = jest
  .fn()
  .mockImplementation(() => Promise.resolve(mockApplicationData));
const mockImportSchema = jest.fn().mockReturnValue({ default: ['table'] });

jest.mock('../ApplicationConfiguration/ApplicationConfiguration', () =>
  jest.fn().mockImplementation(({ onConfigSave }) => (
    <div data-testid="application-configuration">
      <button onClick={() => onConfigSave({ formData: {} })}>
        Save Config
      </button>
    </div>
  ))
);

jest.mock('../../../../rest/applicationAPI', () => ({
  configureApp: jest.fn(),
  deployApp: jest.fn().mockImplementation(() => mockDeployApp()),
  getApplicationByName: jest
    .fn()
    .mockImplementation(() => mockGetApplicationByName()),
  patchApplication: jest.fn().mockImplementation(() => mockPatchApplication()),
  restoreApp: jest.fn().mockImplementation(() => mockRestoreApp()),
  triggerOnDemandApp: jest
    .fn()
    .mockImplementation(() => mockTriggerOnDemandApp()),
  uninstallApp: jest
    .fn()
    .mockImplementation((...args) => mockUninstallApp(...args)),
}));

jest.mock('../../../../utils/date-time/DateTimeUtils', () => ({
  getRelativeTime: jest.fn().mockReturnValue('getRelativeTime'),
}));

jest.mock('../../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn(),
}));

jest.mock('../../../../utils/JSONSchemaFormUtils', () => ({
  formatFormDataForSubmit: jest.fn(),
}));

jest.mock('../../../../utils/RouterUtils', () => ({
  getSettingPath: jest.fn().mockImplementation((path) => path),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn().mockImplementation(() => mockShowErrorToast()),
  showSuccessToast: jest.fn().mockImplementation(() => mockShowSuccessToast()),
}));

jest.mock('../../../common/FormBuilderV1/FormBuilderV1', () =>
  jest
    .fn()
    .mockImplementation(({ onSubmit }) => (
      <button onClick={onSubmit}>Configure Save</button>
    ))
);

jest.mock(
  '../../../common/ManageButtonContentItem/ManageButtonContentItem.component',
  () => ({
    ManageButtonItemLabel: jest
      .fn()
      .mockImplementation(({ name }) => <div>{name}</div>),
  })
);

jest.mock('../../../Modals/ConfirmationModal/ConfirmationModal', () =>
  jest.fn().mockImplementation(({ visible, onConfirm, onCancel }) => (
    <>
      {visible ? 'Confirmation Modal is open' : 'Confirmation Modal is close'}
      <button onClick={onConfirm}>Confirm Confirmation Modal</button>
      <button onClick={onCancel}>Cancel Confirmation Modal</button>
    </>
  ))
);

jest.mock('../AppLogo/AppLogo.component', () =>
  jest.fn().mockImplementation(() => <>AppLogo</>)
);

jest.mock('../AppRunsHistory/AppRunsHistory.component', () =>
  jest.fn().mockReturnValue(<div>AppRunsHistory</div>)
);

jest.mock('../AppLiveIndexing/AppLiveIndexing.component', () =>
  jest.fn().mockReturnValue(<div>AppLiveIndexing</div>)
);

jest.mock('../AppSchedule/AppSchedule.component', () =>
  jest
    .fn()
    .mockImplementation(({ onSave, onDemandTrigger, onDeployTrigger }) => (
      <>
        AppSchedule
        <button onClick={onSave}>Save AppSchedule</button>
        <button onClick={onDemandTrigger}>DemandTrigger AppSchedule</button>
        <button onClick={onDeployTrigger}>DeployTrigger AppSchedule</button>
      </>
    ))
);

jest.mock('./ApplicationsClassBase', () => ({
  importSchema: jest.fn().mockImplementation(() => mockImportSchema()),
  getJSONUISchema: jest.fn().mockReturnValue({}),
  getApplicationConfigurationComponent: jest
    .fn()
    .mockReturnValue(() => <div>MockApplicationConfiguration</div>),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

// The connections table is mocked; its caller-owned paging needs no router here.
jest.mock('../../../../hooks/paging/usePaging', () => ({
  usePaging: () => ({
    currentPage: 1,
    pageSize: 25,
    handlePageChange: jest.fn(),
    handlePageSizeChange: jest.fn(),
  }),
}));

const renderAppDetails = async () => {
  render(<AppDetails />);
  await waitForElementToBeRemoved(() => screen.getByText('Loader'));
};

const ConfirmAction = (buttonLabel: string) => {
  fireEvent.click(screen.getByRole('menuitem', { name: buttonLabel }));

  expect(screen.getByText('Confirmation Modal is open')).toBeInTheDocument();

  fireEvent.click(
    screen.getByRole('button', { name: 'Confirm Confirmation Modal' })
  );
};

describe('AppDetails component', () => {
  beforeEach(() => {
    mockImportSchema.mockReset();
    mockImportSchema.mockReturnValue({ default: ['table'] });
    mockIsAdminUser.mockReturnValue(true);
  });

  it('actions check in AppDetails component', async () => {
    await renderAppDetails();

    expect(screen.getByText('Confirmation Modal is close')).toBeInTheDocument();

    // back button
    fireEvent.click(
      screen.getByRole('button', { name: 'label.browse-app-plural' })
    );

    expect(mockNavigate).toHaveBeenCalledWith(
      GlobalSettingOptions.APPLICATIONS
    );

    // menu items
    fireEvent.click(screen.getByTestId('manage-button'));

    // uninstall app
    ConfirmAction('label.uninstall');

    expect(mockUninstallApp).toHaveBeenCalledWith(expect.anything(), true);
    expect(mockNavigate).toHaveBeenCalledWith(
      GlobalSettingOptions.APPLICATIONS
    );

    // disable app; the menu closes after each action, so reopen it
    fireEvent.click(screen.getByTestId('manage-button'));
    ConfirmAction('label.disable');

    expect(mockUninstallApp).toHaveBeenCalledWith(expect.anything(), false);
    expect(mockNavigate).toHaveBeenCalledWith(
      GlobalSettingOptions.APPLICATIONS
    );
  });

  it('check for restore button', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      deleted: true,
    });

    await renderAppDetails();

    fireEvent.click(screen.getByTestId('manage-button'));

    expect(screen.getByText('Confirmation Modal is close')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('menuitem', { name: 'label.restore' }));

    expect(screen.getByText('Confirmation Modal is open')).toBeInTheDocument();

    // Drive the confirm click inside `act` so the awaited `handleRestore`
    // chain (restore -> toast -> navigate) and the subsequent `setLoadingState`
    // in `onConfirmAction`'s finally all flush before we assert.
    await act(async () => {
      fireEvent.click(
        screen.getByRole('button', { name: 'Confirm Confirmation Modal' })
      );
    });

    expect(mockRestoreApp).toHaveBeenCalledTimes(1);
    expect(mockShowSuccessToast).toHaveBeenCalled();
    expect(mockNavigate).toHaveBeenCalledWith(
      GlobalSettingOptions.APPLICATIONS
    );
  });

  it('Schedule and Recent Runs tab should not be visible for NoScheduleApps', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      scheduleType: 'NoSchedule',
      deleted: true,
    });

    await renderAppDetails();

    // Narrow the scope to the tablist within the container
    const tabList = screen.getByTestId('tabs');

    expect(
      within(tabList).getByRole('tab', { name: 'label.configuration' })
    ).toBeInTheDocument();

    expect(
      within(tabList).queryByRole('tab', { name: 'label.schedule' })
    ).not.toBeInTheDocument();

    expect(
      within(tabList).queryByRole('tab', { name: 'label.recent-run-plural' })
    ).not.toBeInTheDocument();
  });

  it('Schedule tab Actions check', async () => {
    await renderAppDetails();

    fireEvent.click(
      screen.getByRole('button', { name: 'DemandTrigger AppSchedule' })
    );

    expect(mockTriggerOnDemandApp).toHaveBeenCalled();

    fireEvent.click(
      screen.getByRole('button', { name: 'DeployTrigger AppSchedule' })
    );

    expect(mockDeployApp).toHaveBeenCalled();
    expect(mockGetApplicationByName).toHaveBeenCalled();
  });

  it('logs schema import failures before showing the fallback toast', async () => {
    mockImportSchema.mockRejectedValueOnce(new Error('schema missing'));

    await renderAppDetails();

    expect(mockShowErrorToast).toHaveBeenCalled();
  });

  it('should render the MCP configuration tab for an admin even without appConfiguration', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      name: 'McpApplication',
      scheduleType: 'NoSchedule',
      appConfiguration: undefined,
      allowConfiguration: false,
    });

    await renderAppDetails();

    expect(
      within(screen.getByTestId('tabs')).getByRole('tab', {
        name: 'label.configuration',
      })
    ).toBeInTheDocument();
    expect(
      screen.getByText('MockMcpApplicationConfiguration')
    ).toBeInTheDocument();

    const tabNames = within(screen.getByTestId('tabs'))
      .getAllByRole('tab')
      .map((tab) => tab.textContent);

    expect(tabNames.indexOf('label.connection-plural')).toBe(
      tabNames.indexOf('label.configuration') + 1
    );
    expect(tabNames.indexOf('label.mcp-registered-clients')).toBe(
      tabNames.indexOf('label.connection-plural') + 1
    );
  });

  it('keeps MCP administration available when the application is disabled', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      name: 'McpApplication',
      enabled: false,
      scheduleType: 'NoSchedule',
      appConfiguration: undefined,
      allowConfiguration: false,
    });
    await renderAppDetails();

    expect(
      screen.getByText('MockMcpApplicationConfiguration')
    ).toBeInTheDocument();
  });

  it('should hide the MCP configuration tab from non admins', async () => {
    mockIsAdminUser.mockReturnValue(false);
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      name: 'McpApplication',
      scheduleType: 'NoSchedule',
      appConfiguration: undefined,
      allowConfiguration: false,
    });

    await renderAppDetails();

    expect(screen.queryByText('MockMcpClientsTable')).not.toBeInTheDocument();
    expect(screen.queryByTestId('tabs')).not.toBeInTheDocument();
    expect(
      screen.getByText('message.app-no-settings-to-manage')
    ).toBeInTheDocument();
    expect(
      screen.queryByText('MockMcpApplicationConfiguration')
    ).not.toBeInTheDocument();
  });

  it('should show an empty state instead of an empty tab card when the app has no tabs', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      name: 'AIChatApplication',
      scheduleType: 'NoSchedule',
      appConfiguration: undefined,
      allowConfiguration: false,
    });

    await renderAppDetails();

    expect(screen.queryByTestId('tabs')).not.toBeInTheDocument();
    expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
    expect(
      screen.getByText('message.app-no-settings-to-manage')
    ).toBeInTheDocument();
  });

  it('should report a schema load failure instead of the no-settings empty state', async () => {
    mockGetApplicationByName.mockReturnValueOnce({
      ...mockApplicationData,
      name: 'AIChatApplication',
      scheduleType: 'NoSchedule',
      allowConfiguration: false,
    });
    mockImportSchema.mockImplementationOnce(() => {
      throw new Error('schema missing');
    });

    await renderAppDetails();

    expect(screen.queryByTestId('tabs')).not.toBeInTheDocument();
    expect(
      screen.getAllByText('server.no-application-schema-found').length
    ).toBeGreaterThan(0);
    expect(
      screen.queryByText('message.app-no-settings-to-manage')
    ).not.toBeInTheDocument();
  });
});
