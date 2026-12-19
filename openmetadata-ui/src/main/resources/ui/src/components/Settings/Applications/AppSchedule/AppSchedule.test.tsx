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
  fireEvent,
  render,
  screen,
  waitFor,
  waitForElementToBeRemoved,
} from '@testing-library/react';
import {
  AppType,
  ScheduleTimeline,
  ScheduleType,
} from '../../../../generated/entity/applications/app';
import { EntityReference } from '../../../../generated/tests/testSuite';
import { mockApplicationData } from '../../../../mocks/rests/applicationAPI.mock';
import { getScheduleOptionsFromSchedules } from '../../../../utils/CronExpressionUtils';
import AppSchedule from './AppSchedule.component';

const mockGetIngestionPipelineByFqn = jest.fn().mockResolvedValue({
  deployed: false,
});
const mockOnSave = jest.fn();
const mockOnDemandTrigger = jest.fn();
const mockOnDeployTrigger = jest.fn();

jest.mock('../../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelineByFqn: jest
    .fn()
    .mockImplementation((...args) => mockGetIngestionPipelineByFqn(...args)),
}));

jest.mock('../../Services/AddIngestion/Steps/ScheduleInterval', () =>
  jest.fn().mockImplementation(({ onChange }) => (
    <div>
      ScheduleInterval
      <button onClick={() => onChange('0 12 * * *')}>Change schedule</button>
    </div>
  ))
);

jest.mock('../../../common/Loader/Loader', () => {
  return jest.fn().mockImplementation(() => <p>Loader</p>);
});

jest.mock('../AppRunsHistory/AppRunsHistory.component', () =>
  jest.fn().mockImplementation(() => <div>AppRunsHistory</div>)
);

const mockProps1 = {
  appData: {
    ...mockApplicationData,
    name: 'DataInsightsReportApplication',
  },
  loading: {
    isRunLoading: false,
    isDeployLoading: false,
  },
  jsonSchema: {},
  onSave: mockOnSave,
  onDemandTrigger: mockOnDemandTrigger,
  onDeployTrigger: mockOnDeployTrigger,
};

const mockProps2 = {
  ...mockProps1,
  appData: {
    ...mockProps1.appData,
    appType: AppType.External,
    pipelines: [{}] as EntityReference[],
    appSchedule: null,
    scheduleType: ScheduleType.Scheduled,
    name: 'DataInsightsReportApplication',
  },
};

const mockProps3 = {
  ...mockProps1,
  appData: {
    ...mockProps1.appData,
    deleted: true,
  },
};

jest.mock('../../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: jest.fn().mockReturnValue({
    config: {
      limits: {
        config: {
          featureLimits: [
            { name: 'app', pipelineSchedules: ['daily', 'weekly'] },
          ],
        },
      },
    },
  }),
}));

jest.mock('../../../../utils/CronExpressionUtils', () => ({
  getCronDefaultValue: jest.fn().mockReturnValue('0 0 * * *'),
  getScheduleOptionsFromSchedules: jest.fn().mockReturnValue([]),
}));

describe('AppSchedule component', () => {
  it('should render necessary elements for mockProps1', async () => {
    render(<AppSchedule {...mockProps1} />);

    expect(screen.getByText('label.schedule-type')).toBeInTheDocument();
    // label.schedule-interval is gated on cronString being non-empty, which
    // now resolves async after cronstrue lazy-loads (PR-7 of bundle-size
    // follow-up). findBy* awaits the async render.
    expect(
      await screen.findByText('label.schedule-interval')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('cron-string')).toBeInTheDocument();
    expect(
      screen.queryByTestId('update-schedule-modal')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.edit' }));

    expect(screen.getByTestId('update-schedule-modal')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.cancel' }));

    expect(
      screen.queryByTestId('update-schedule-modal')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.run-now' }));

    expect(mockOnDemandTrigger).toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'label.edit' }));

    expect(screen.getByTestId('update-schedule-modal')).toBeInTheDocument();
  });

  it('should render necessary elements based on mockProps2', async () => {
    render(<AppSchedule {...mockProps2} />);

    await waitForElementToBeRemoved(() => screen.getByText('Loader'));

    expect(screen.queryByText('label.run-now')).not.toBeInTheDocument();

    expect(screen.queryByText('label.schedule-type')).not.toBeInTheDocument();
    expect(
      screen.queryByText('label.schedule-interval')
    ).not.toBeInTheDocument();

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledWith('');
    expect(
      screen.getByText('message.no-ingestion-pipeline-found')
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.deploy' }));

    expect(mockOnDeployTrigger).toHaveBeenCalled();
  });

  it('check methods in AppSchedule component', async () => {
    render(<AppSchedule {...mockProps1} />);

    expect(
      screen.queryByTestId('update-schedule-modal')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.edit' }));

    expect(screen.getByTestId('update-schedule-modal')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Change schedule' }));
    fireEvent.click(screen.getByRole('button', { name: 'label.save' }));

    expect(mockOnSave).toHaveBeenCalledWith('0 12 * * *', undefined);

    await waitFor(() =>
      expect(
        screen.queryByTestId('update-schedule-modal')
      ).not.toBeInTheDocument()
    );
  });

  it('hands Edit to onEditSchedule instead of opening the dialog', () => {
    const onEditSchedule = jest.fn();
    render(<AppSchedule {...mockProps1} onEditSchedule={onEditSchedule} />);

    fireEvent.click(screen.getByRole('button', { name: 'label.edit' }));

    expect(onEditSchedule).toHaveBeenCalled();
    expect(
      screen.queryByTestId('update-schedule-modal')
    ).not.toBeInTheDocument();
  });

  it('should show application disable message if appData.deleted is true', () => {
    render(<AppSchedule {...mockProps3} />);

    expect(
      screen.getByText('message.application-disabled-message')
    ).toBeInTheDocument();
  });

  it('should show runtime disabled reason when app is unavailable', () => {
    render(
      <AppSchedule
        {...mockProps1}
        disabled
        disabledReason="message.cache-service-not-configured-message"
      />
    );

    expect(
      screen.getByText('message.cache-service-not-configured-message')
    ).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'label.run-now' })).toBeNull();
  });

  it('if failed in fetch pipelineDetails, should not show AppRunsHistory', () => {
    mockGetIngestionPipelineByFqn.mockRejectedValueOnce({});
    render(<AppSchedule {...mockProps2} />);

    expect(screen.queryByText('AppRunsHistory')).not.toBeInTheDocument();
  });

  it('should call getScheduleOptionsFromSchedules with application pipelineStatus values', () => {
    mockGetIngestionPipelineByFqn.mockRejectedValueOnce({});
    render(
      <AppSchedule
        {...mockProps1}
        appData={{
          ...mockApplicationData,
          name: 'something',
          appType: AppType.Internal,
        }}
      />
    );

    expect(getScheduleOptionsFromSchedules).toHaveBeenCalledWith([
      'daily',
      'weekly',
    ]);
  });

  it('hides actions the user has no permission for', () => {
    render(
      <AppSchedule
        {...mockProps1}
        canDeploy={false}
        canEdit={false}
        canTrigger={false}
      />
    );

    expect(screen.queryByRole('button', { name: 'label.edit' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'label.run-now' })).toBeNull();
  });

  it('does not refetch the pipeline when only the schedule changes', async () => {
    mockGetIngestionPipelineByFqn.mockClear();
    const { rerender } = render(<AppSchedule {...mockProps2} />);
    await waitForElementToBeRemoved(() => screen.getByText('Loader'));

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);

    rerender(
      <AppSchedule
        {...mockProps2}
        appData={{
          ...mockProps2.appData,
          appSchedule: { scheduleTimeline: ScheduleTimeline.None },
        }}
      />
    );

    expect(screen.queryByText('Loader')).not.toBeInTheDocument();
    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
  });

  it('names the stored zone as an offset on the schedule interval', async () => {
    render(
      <AppSchedule
        {...mockProps1}
        appData={{
          ...mockProps1.appData,
          appSchedule: {
            scheduleTimeline: ScheduleTimeline.Custom,
            cronExpression: '0 0 * * *',
            timezone: 'Asia/Kolkata',
          },
        }}
      />
    );

    expect(await screen.findByTestId('cron-string')).toHaveTextContent(
      /^At 12:00 AM \(UTC\+05:30\)$/
    );
    expect(screen.queryByTestId('schedule-timezone')).not.toBeInTheDocument();
  });

  it('names UTC on the schedule interval of an app with no stored zone', async () => {
    render(<AppSchedule {...mockProps1} />);

    expect(await screen.findByTestId('cron-string')).toHaveTextContent(
      /\(UTC\+00:00\)$/
    );
  });
});
