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
  waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ScheduleType } from '../../generated/entity/applications/app';
import { AppMarketPlaceDefinition } from '../../generated/entity/applications/marketplace/appMarketPlaceDefinition';
import { getMarketPlaceAppDetailsPath } from '../../utils/RouterUtils';
import AppInstall from './AppInstall.component';

const mockNavigate = jest.fn();
const mockShowErrorToast = jest.fn();
const mockShowSuccessToast = jest.fn();
const mockFormatFormDataForSubmit = jest.fn();
const mockInstallApplication = jest.fn().mockResolvedValue({});
const mockGetMarketPlaceApplicationByFqn = jest
  .fn()
  .mockResolvedValue({} as AppMarketPlaceDefinition);
const ERROR = 'ERROR';
const MARKETPLACE_DATA = {
  allowConfiguration: true,
};

const NO_SCHEDULE_DATA = {
  scheduleType: ScheduleType.NoSchedule,
  allowConfiguration: true,
};

jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

jest.mock(
  '../../components/Settings/Services/AddIngestion/Steps/ScheduleInterval',
  () =>
    jest
      .fn()
      .mockImplementation(({ onChange, onTimezoneChange, timezone, value }) => (
        <div>
          ScheduleInterval
          <span data-testid="schedule-value">{value}</span>
          <span
            data-has-timezone-picker={String(Boolean(onTimezoneChange))}
            data-testid="schedule-timezone"
            data-timezone={timezone}
          />
          <button onClick={() => onChange('0 12 * * *')}>
            Change schedule
          </button>
        </div>
      ))
);

jest.mock(
  '../../components/Settings/Applications/AppDetails/ApplicationsClassBase',
  () => ({
    importSchema: jest.fn().mockResolvedValue({}),
    getJSONUISchema: jest.fn().mockReturnValue({}),
    getApplicationConfigurationComponent: jest
      .fn()
      .mockReturnValue(
        ({
          onConfigSave,
          onCancel,
        }: {
          onConfigSave: (data: { formData: Record<string, unknown> }) => void;
          onCancel: () => void;
        }) => (
          <div>
            FormBuilder
            <button onClick={() => onConfigSave({ formData: {} })}>
              Submit FormBuilder
            </button>
            <button onClick={onCancel}>Cancel FormBuilder</button>
          </div>
        )
      ),
  })
);

jest.mock(
  '../../components/Settings/Applications/AppInstallVerifyCard/AppInstallVerifyCard.component',
  () =>
    jest.fn().mockImplementation(({ onSave, onCancel }) => (
      <>
        AppInstallVerifyCard
        <button onClick={onSave}>Save AppInstallVerifyCard</button>
        <button onClick={onCancel}>Cancel AppInstallVerifyCard</button>
      </>
    ))
);

jest.mock('../../components/common/FormBuilderV1/FormBuilderV1', () =>
  jest.fn().mockImplementation(({ onSubmit, onCancel }) => (
    <div>
      FormBuilder
      <button onClick={onSubmit}>Submit FormBuilder</button>
      <button onClick={onCancel}>Cancel FormBuilder</button>
    </div>
  ))
);

jest.mock(
  '../../components/Settings/Services/Ingestion/IngestionStepper/IngestionStepper.component',
  () => jest.fn().mockImplementation(() => <div>IngestionStepper</div>)
);

jest.mock('../../components/common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div>Loader</div>)
);

jest.mock('../../components/PageLayoutV1/PageLayoutV1', () =>
  jest.fn().mockImplementation(({ pageTitle, children }) => (
    <div>
      PageLayoutV1
      <p>{pageTitle}</p>
      {children}
      {}
    </div>
  ))
);

jest.mock('../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'test-fqn' }),
}));

jest.mock('../../rest/applicationAPI', () => ({
  installApplication: jest.fn((...args) => mockInstallApplication(...args)),
}));

jest.mock('../../rest/applicationMarketPlaceAPI', () => ({
  getMarketPlaceApplicationByFqn: jest.fn(() =>
    mockGetMarketPlaceApplicationByFqn()
  ),
}));

jest.mock('../../utils/EntityDisplayPureUtils', () => ({
  getEntityMissingError: jest.fn(),
}));
jest.mock('../../utils/JSONSchemaFormUtils', () => ({
  formatFormDataForSubmit: jest.fn(() => mockFormatFormDataForSubmit()),
}));

jest.mock('../../utils/RouterUtils', () => ({
  getMarketPlaceAppDetailsPath: jest.fn(),
  getSettingPath: jest.fn(),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn((...args) => mockShowErrorToast(...args)),
  showSuccessToast: jest.fn((...args) => mockShowSuccessToast(...args)),
}));

describe('AppInstall component', () => {
  it('should render necessary elements', async () => {
    await act(async () => {
      render(<AppInstall />);
    });

    expect(mockGetMarketPlaceApplicationByFqn).toHaveBeenCalled();

    expect(screen.getByText('PageLayoutV1')).toBeInTheDocument();
    expect(screen.getByText('IngestionStepper')).toBeInTheDocument();
    expect(screen.getByText('AppInstallVerifyCard')).toBeInTheDocument();
  });

  it('actions check without allowConfiguration', async () => {
    await act(async () => {
      render(<AppInstall />);
    });

    // change ActiveServiceStep to 3
    fireEvent.click(
      screen.getByRole('button', { name: 'Save AppInstallVerifyCard' })
    );

    expect(screen.getByText('ScheduleInterval')).toBeInTheDocument();
    expect(screen.queryByText('AppInstallVerifyCard')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Change schedule' }));
    fireEvent.click(screen.getByTestId('deploy-button'));

    expect(mockInstallApplication).toHaveBeenCalled();
    expect(mockInstallApplication).toHaveBeenCalledWith(
      expect.objectContaining({
        appSchedule: expect.objectContaining({
          cronExpression: '0 12 * * *',
        }),
      })
    );

    await waitFor(() =>
      expect(mockShowSuccessToast).toHaveBeenCalledWith(
        'message.app-installed-successfully'
      )
    );

    // change ActiveServiceStep to 1
    fireEvent.click(screen.getByTestId('back-button'));

    expect(screen.getByText('AppInstallVerifyCard')).toBeInTheDocument();

    fireEvent.click(
      screen.getByRole('button', { name: 'Cancel AppInstallVerifyCard' })
    );

    // will call for Submit ScheduleInterval and Cancel AppInstallVerifyCard
    expect(mockNavigate).toHaveBeenCalledTimes(1);
  });

  // A new app runs in the server's zone (UTC), so the step names UTC, offers
  // no picker and sends no zone (ADR:2026-12-18-schedules-show-their-zone-as-a-utc-offset).
  it('names UTC on the schedule step and sends no zone on install', async () => {
    await act(async () => {
      render(<AppInstall />);
    });

    fireEvent.click(
      screen.getByRole('button', { name: 'Save AppInstallVerifyCard' })
    );

    expect(screen.getByTestId('schedule-timezone')).toHaveAttribute(
      'data-timezone',
      'UTC'
    );
    expect(screen.getByTestId('schedule-timezone')).toHaveAttribute(
      'data-has-timezone-picker',
      'false'
    );

    fireEvent.click(screen.getByRole('button', { name: 'Change schedule' }));
    fireEvent.click(screen.getByTestId('deploy-button'));

    expect(mockInstallApplication).toHaveBeenCalledTimes(1);
    expect(
      mockInstallApplication.mock.calls[0][0].appSchedule
    ).not.toHaveProperty('timezone');
  });

  it('actions check with allowConfiguration', async () => {
    mockGetMarketPlaceApplicationByFqn.mockResolvedValueOnce(MARKETPLACE_DATA);

    render(<AppInstall />);

    // change ActiveServiceStep to 2

    fireEvent.click(
      await screen.findByRole('button', { name: 'Save AppInstallVerifyCard' })
    );

    expect(screen.getByText('FormBuilder')).toBeInTheDocument();
    expect(screen.queryByText('AppInstallVerifyCard')).not.toBeInTheDocument();

    // change ActiveServiceStep to 3

    fireEvent.click(screen.getByRole('button', { name: 'Submit FormBuilder' }));

    expect(screen.getByText('ScheduleInterval')).toBeInTheDocument();

    // change ActiveServiceStep to 2
    fireEvent.click(screen.getByTestId('back-button'));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel FormBuilder' }));

    expect(screen.getByText('AppInstallVerifyCard')).toBeInTheDocument();
  });

  it('preserves the selected schedule across back and forward navigation', async () => {
    mockGetMarketPlaceApplicationByFqn.mockResolvedValueOnce(MARKETPLACE_DATA);

    render(<AppInstall />);

    fireEvent.click(
      await screen.findByRole('button', { name: 'Save AppInstallVerifyCard' })
    );
    fireEvent.click(screen.getByRole('button', { name: 'Submit FormBuilder' }));
    fireEvent.click(screen.getByRole('button', { name: 'Change schedule' }));
    fireEvent.click(screen.getByTestId('back-button'));
    fireEvent.click(screen.getByRole('button', { name: 'Submit FormBuilder' }));

    expect(screen.getByTestId('schedule-value')).toHaveTextContent(
      '0 12 * * *'
    );
  });

  it('actions check with schedule type noSchedule', async () => {
    mockGetMarketPlaceApplicationByFqn.mockResolvedValueOnce(NO_SCHEDULE_DATA);

    await act(async () => {
      render(<AppInstall />);
    });

    // change ActiveServiceStep to 2

    fireEvent.click(
      screen.getByRole('button', { name: 'Save AppInstallVerifyCard' })
    );

    expect(await screen.findByText('FormBuilder')).toBeInTheDocument();
    expect(screen.queryByText('AppInstallVerifyCard')).not.toBeInTheDocument();

    // submit the form here
    fireEvent.click(screen.getByRole('button', { name: 'Submit FormBuilder' }));

    expect(mockInstallApplication).toHaveBeenCalled();
  });

  it('redirects a disabled (paid or unavailable) app back to its details page', async () => {
    (getMarketPlaceAppDetailsPath as jest.Mock).mockReturnValueOnce(
      '/marketplace/apps/test-fqn'
    );
    mockGetMarketPlaceApplicationByFqn.mockResolvedValueOnce({
      ...MARKETPLACE_DATA,
      enabled: false,
    });

    await act(async () => {
      render(<AppInstall />);
    });

    expect(mockNavigate).toHaveBeenCalledWith('/marketplace/apps/test-fqn', {
      replace: true,
    });
    expect(screen.queryByText('AppInstallVerifyCard')).not.toBeInTheDocument();
  });

  it('errors check in fetching application data', async () => {
    mockGetMarketPlaceApplicationByFqn.mockRejectedValueOnce(ERROR);

    await act(async () => {
      render(<AppInstall />);
    });

    expect(mockShowErrorToast).toHaveBeenCalledWith(
      'server.no-application-schema-found'
    );
    expect(
      screen.getByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
  });

  it('error check in installing application', async () => {
    mockInstallApplication.mockRejectedValueOnce(ERROR);

    await act(async () => {
      render(<AppInstall />);
    });

    // change ActiveServiceStep to 3
    act(() => {
      userEvent.click(
        screen.getByRole('button', { name: 'Save AppInstallVerifyCard' })
      );
    });

    expect(await screen.findByText('ScheduleInterval')).toBeInTheDocument();

    await act(async () => {
      userEvent.click(screen.getByTestId('deploy-button'));
    });

    await waitFor(() => expect(mockShowErrorToast).toHaveBeenCalledWith(ERROR));
  });
});
