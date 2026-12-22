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
import { act, render, screen, within } from '@testing-library/react';
import { Settings, Zone } from 'luxon';
import { ONE_MINUTE_IN_MILLISECOND } from '../../../../constants/constants';
import { DetailPageWidgetKeys } from '../../../../enums/CustomizeDetailPage.enum';
import {
  DashboardDataModel,
  DashboardServiceType,
  DataModelType,
} from '../../../../generated/entity/data/dashboardDataModel';
import {
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { useEnUsTranslations } from '../../../../test/unit/enUsTranslation';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { RefreshScheduleCard } from './RefreshScheduleCard';

jest.mock('../../../Customization/GenericProvider/GenericContext');

// Monday 21 December 2026, 10:28 UTC.
const NOW = Date.UTC(2026, 11, 21, 10, 28);
const TWO_WEEKS_AGO = NOW - 14 * 24 * 60 * 60 * 1000;

const dailyAt = (time: string, enabled: boolean): RefreshSchedule => ({
  kind: RefreshScheduleKind.DataRefresh,
  enabled,
  days: Object.values(Weekday),
  times: [time],
  timezone: 'UTC',
  sourceTimezone: 'UTC',
});

const powerBIModel = (
  fields: Partial<DashboardDataModel> = {}
): DashboardDataModel =>
  ({
    name: 'sales',
    serviceType: DashboardServiceType.PowerBI,
    dataModelType: DataModelType.PowerBIDataModel,
    ...fields,
  } as DashboardDataModel);

const lookerModel = (fields: Partial<DashboardDataModel> = {}) =>
  powerBIModel({
    serviceType: DashboardServiceType.Looker,
    dataModelType: DataModelType.LookMlExplore,
    ...fields,
  });

const renderCard = (data: DashboardDataModel) => {
  const filterWidgets = jest.fn();
  (useGenericContext as jest.Mock).mockReturnValue({ data, filterWidgets });
  render(<RefreshScheduleCard />);

  return { filterWidgets };
};

describe('RefreshScheduleCard', () => {
  let zone: Zone;
  let now: () => number;

  beforeEach(() => {
    zone = Settings.defaultZone;
    now = Settings.now;
    Settings.defaultZone = 'UTC';
    Settings.now = () => NOW;
    useEnUsTranslations();
  });

  afterEach(() => {
    jest.useRealTimers();
    Settings.defaultZone = zone;
    Settings.now = now;
  });

  it('shows a running schedule with its next and last successful refresh', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [dailyAt('15:28', true)],
        lifeCycle: { updated: { timestamp: TWO_WEEKS_AGO } },
      })
    );
    const nextRefresh = within(screen.getByTestId('next-refresh'));
    const lastRefresh = within(screen.getByTestId('last-successful-refresh'));

    expect(screen.getByText('Refresh schedule')).toBeInTheDocument();
    expect(screen.getByText('Every day at 15:28')).toBeInTheDocument();
    expect(screen.getByText('On')).toBeInTheDocument();
    expect(screen.getByText('UTC · scheduled refresh')).toBeInTheDocument();
    expect(
      nextRefresh.getByText('Dec 21, 2026, 03:28 PM (UTC+00:00)')
    ).toBeInTheDocument();
    expect(nextRefresh.getByText('in 5 hours')).toBeInTheDocument();
    expect(
      lastRefresh.getByText('Dec 07, 2026, 10:28 AM (UTC+00:00)')
    ).toBeInTheDocument();
    expect(lastRefresh.getByText('14 days ago')).toBeInTheDocument();
  });

  it('moves on to the following refresh once one passes while the page is open', () => {
    jest.useFakeTimers();
    renderCard(powerBIModel({ refreshSchedules: [dailyAt('10:29', true)] }));
    const nextRefresh = () => within(screen.getByTestId('next-refresh'));

    expect(
      nextRefresh().getByText('Dec 21, 2026, 10:29 AM (UTC+00:00)')
    ).toBeInTheDocument();
    expect(nextRefresh().getByText('in 1 minute')).toBeInTheDocument();

    act(() => {
      Settings.now = () => NOW + 2 * ONE_MINUTE_IN_MILLISECOND;
      jest.advanceTimersByTime(ONE_MINUTE_IN_MILLISECOND);
    });

    expect(
      nextRefresh().getByText('Dec 22, 2026, 10:29 AM (UTC+00:00)')
    ).toBeInTheDocument();
    expect(nextRefresh().getByText('in 23 hours')).toBeInTheDocument();
  });

  it('says a switched-off schedule has no next refresh', () => {
    renderCard(powerBIModel({ refreshSchedules: [dailyAt('02:00', false)] }));

    expect(screen.getByText('Off')).toBeInTheDocument();
    expect(
      screen.getByText('UTC · scheduled refresh, paused in Power BI')
    ).toBeInTheDocument();
    expect(
      within(screen.getByTestId('next-refresh')).getByText(
        'None while the schedule is off'
      )
    ).toBeInTheDocument();
  });

  it('reads "Not reported" on a Power BI model whose schedule was never read', () => {
    renderCard(powerBIModel());
    const lastRefresh = within(screen.getByTestId('last-successful-refresh'));

    expect(screen.getByText('Not reported')).toBeInTheDocument();
    expect(
      screen.getByText(
        'Power BI has not reported a refresh schedule for this model.'
      )
    ).toBeInTheDocument();
    expect(screen.queryByTestId('next-refresh')).not.toBeInTheDocument();
    expect(lastRefresh.getByText('Not available')).toBeInTheDocument();
    expect(
      lastRefresh.getByText(
        'No completed refresh has been read from Power BI for this model.'
      )
    ).toBeInTheDocument();
  });

  it('lists every schedule a model reports', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [
          dailyAt('02:00', true),
          { kind: RefreshScheduleKind.CacheRefresh, intervalMinutes: 60 },
        ],
      })
    );

    expect(screen.getAllByTestId('refresh-schedule-entry')).toHaveLength(2);
    expect(screen.getByText('Every hour')).toBeInTheDocument();
    expect(screen.getByText('Cache')).toBeInTheDocument();
    expect(
      screen.getByText('Query cache · data stays in the source')
    ).toBeInTheDocument();
  });

  it('shows another connector’s schedule without reading its edit time as a refresh', () => {
    renderCard(
      lookerModel({
        refreshSchedules: [dailyAt('15:28', true)],
        lifeCycle: { updated: { timestamp: TWO_WEEKS_AGO } },
      })
    );

    expect(screen.getByText('Every day at 15:28')).toBeInTheDocument();
    expect(
      screen.queryByTestId('last-successful-refresh')
    ).not.toBeInTheDocument();
  });

  it('leaves no card or empty slot on a model without a schedule', () => {
    const { filterWidgets } = renderCard(lookerModel());

    expect(screen.queryByTestId('refresh-schedule')).not.toBeInTheDocument();
    expect(filterWidgets).toHaveBeenCalledWith([
      DetailPageWidgetKeys.REFRESH_SCHEDULE,
    ]);
  });
});
