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

// Monday 21 December 2026, 10:28 UTC: London keeps UTC+00:00, New York UTC-05:00.
const NOW = Date.UTC(2026, 11, 21, 10, 28);
const HOUR = 60 * ONE_MINUTE_IN_MILLISECOND;
const DAY = 24 * HOUR;

const EVERY_DAY = Object.values(Weekday);
const WEEKDAYS = [
  Weekday.Monday,
  Weekday.Tuesday,
  Weekday.Wednesday,
  Weekday.Thursday,
  Weekday.Friday,
];

const dataRefresh = (schedule: Partial<RefreshSchedule>): RefreshSchedule => ({
  kind: RefreshScheduleKind.DataRefresh,
  enabled: true,
  ...schedule,
});

const dailyAt = (time: string, enabled: boolean) =>
  dataRefresh({
    enabled,
    days: EVERY_DAY,
    times: [time],
    timezone: 'UTC',
    sourceTimezone: 'UTC',
  });

const hourlyCache: RefreshSchedule = {
  kind: RefreshScheduleKind.CacheRefresh,
  intervalMinutes: 60,
  timezone: 'UTC',
};

const refreshedAt = (timestamp: number) => ({
  lifeCycle: { updated: { timestamp } },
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

const nextRefresh = () => screen.getByTestId('next-refresh');
const entries = () => screen.queryAllByTestId('refresh-schedule-entry');
const lastRefresh = () => screen.queryByTestId('last-successful-refresh');

// The week strip as a sighted user reads it, Monday first: the letters of
// the scheduled days, a dot for the rest.
const weekStrip = (entry: HTMLElement) =>
  Array.from(within(entry).getByTestId('refresh-schedule-days').children)
    .map((cell) =>
      (cell as HTMLElement).dataset.set === 'true' ? cell.textContent : '·'
    )
    .join('');

const expectNoStatus = () => {
  expect(screen.queryByText('On')).not.toBeInTheDocument();
  expect(screen.queryByText('Off')).not.toBeInTheDocument();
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

  it('1. Refresh on: counts down to the next refresh of a running schedule', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [
          dataRefresh({
            days: WEEKDAYS,
            times: ['06:00', '12:00', '18:00'],
            timezone: 'Europe/London',
          }),
        ],
        ...refreshedAt(NOW - 3 * HOUR),
      })
    );

    expect(screen.getByText('Refresh schedule')).toBeInTheDocument();
    expect(screen.getByText('On')).toBeInTheDocument();
    expect(nextRefresh()).toHaveTextContent(
      'Next refreshin 1 hourDec 21, 12:00 PM UTC+00:00'
    );
    expect(nextRefresh()).toHaveClass('tw:bg-utility-brand-50');
    expect(screen.getByText('in 1 hour')).toHaveClass(
      'tw:text-brand-secondary'
    );
    expect(entries()).toHaveLength(1);
    expect(entries()[0]).toHaveTextContent(
      'Schedule · UTC+00:00Weekdays at 06:00, 12:00, 18:00'
    );
    expect(weekStrip(entries()[0])).toBe('MTWTF··');
    expect(lastRefresh()).toHaveTextContent(
      'Last successful refresh3 hours ago'
    );
  });

  it('2. Refresh off: says a switched-off schedule is paused', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [
          dataRefresh({
            enabled: false,
            days: [Weekday.Monday, Weekday.Thursday],
            times: ['02:00'],
            timezone: 'Asia/Kolkata',
          }),
        ],
        ...refreshedAt(NOW - 9 * DAY),
      })
    );

    expect(screen.getByText('Off')).toBeInTheDocument();
    expect(nextRefresh()).toHaveTextContent(
      'Next refreshPausedTurned off in Power BI'
    );
    expect(nextRefresh()).toHaveClass('tw:bg-secondary');
    expect(entries()[0]).toHaveTextContent(
      'Schedule · UTC+05:30Mon, Thu at 02:00'
    );
    expect(weekStrip(entries()[0])).toBe('M··T···');
    expect(lastRefresh()).toHaveTextContent('9 days ago');
  });

  it('3. Refresh on + cache: lists the query cache under the schedule', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [
          dataRefresh({
            days: EVERY_DAY,
            times: ['04:00'],
            timezone: 'America/New_York',
          }),
          hourlyCache,
        ],
        ...refreshedAt(NOW - 20 * HOUR),
      })
    );

    expect(screen.getByText('On')).toBeInTheDocument();
    expect(nextRefresh()).toHaveTextContent(
      'Next refreshin 22 hoursDec 22, 09:00 AM UTC+00:00'
    );
    expect(entries().map((entry) => entry.textContent)).toEqual([
      'Schedule · UTC-05:00Every day at 04:00MTWTFSS',
      'Query cacheEvery hour',
    ]);
    expect(lastRefresh()).toHaveTextContent('20 hours ago');
  });

  it('4. Not scheduled: shows no status and no schedule row', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [dataRefresh({ enabled: false })],
        ...refreshedAt(Date.UTC(2026, 10, 21, 10, 28)),
      })
    );

    expectNoStatus();

    expect(nextRefresh()).toHaveTextContent(
      'Next refreshNot scheduledNo scheduled refresh in Power BI'
    );
    expect(nextRefresh()).toHaveClass('tw:bg-secondary');
    expect(entries()).toHaveLength(0);
    expect(lastRefresh()).toHaveTextContent('1 month ago');
  });

  it('5. Not reported: warns that the source sent no refresh data', () => {
    renderCard(powerBIModel());

    expectNoStatus();

    expect(nextRefresh()).toHaveTextContent(
      'Next refreshNot reportedNo refresh data from Power BI'
    );
    expect(nextRefresh()).toHaveClass('tw:bg-utility-warning-50');
    expect(entries()).toHaveLength(0);
    expect(lastRefresh()).not.toBeInTheDocument();
  });

  it('6. Long schedule: lists every day and time in full', () => {
    renderCard(
      powerBIModel({
        refreshSchedules: [
          dataRefresh({
            days: [
              Weekday.Monday,
              Weekday.Tuesday,
              Weekday.Wednesday,
              Weekday.Friday,
            ],
            times: ['06:00', '09:00', '12:00', '15:00', '18:00', '21:00'],
            timezone: 'Europe/London',
          }),
        ],
      })
    );

    expect(
      screen.getByText(
        'Mon, Tue, Wed, Fri at 06:00, 09:00, 12:00, 15:00, 18:00, 21:00'
      )
    ).toBeInTheDocument();
    expect(weekStrip(entries()[0])).toBe('MTW·F··');
  });

  it('keeps the last refresh it read when the source reported no schedule', () => {
    renderCard(powerBIModel(refreshedAt(NOW - 3 * HOUR)));

    expect(nextRefresh()).toHaveTextContent(
      'Next refreshNot reportedNo refresh schedule from Power BI'
    );
    expect(lastRefresh()).toHaveTextContent('3 hours ago');
  });

  it('names no next refresh for a query cache that runs on an interval', () => {
    renderCard(powerBIModel({ refreshSchedules: [hourlyCache] }));

    expect(screen.getByText('On')).toBeInTheDocument();
    expect(screen.queryByTestId('next-refresh')).not.toBeInTheDocument();
    expect(entries()[0]).toHaveTextContent('Query cacheEvery hour');
  });

  it('moves on to the following refresh once one passes while the page is open', () => {
    jest.useFakeTimers();
    renderCard(powerBIModel({ refreshSchedules: [dailyAt('10:29', true)] }));

    expect(nextRefresh()).toHaveTextContent(
      'in 1 minuteDec 21, 10:29 AM UTC+00:00'
    );

    act(() => {
      Settings.now = () => NOW + 2 * ONE_MINUTE_IN_MILLISECOND;
      jest.advanceTimersByTime(ONE_MINUTE_IN_MILLISECOND);
    });

    expect(nextRefresh()).toHaveTextContent(
      'in 23 hoursDec 22, 10:29 AM UTC+00:00'
    );
  });

  it('shows another connector’s schedule without reading its edit time as a refresh', () => {
    renderCard(
      lookerModel({
        refreshSchedules: [dailyAt('15:28', true)],
        ...refreshedAt(NOW - 3 * HOUR),
      })
    );

    expect(screen.getByText('Every day at 15:28')).toBeInTheDocument();
    expect(lastRefresh()).not.toBeInTheDocument();
  });

  it('leaves no card or empty slot on a model without a schedule', () => {
    const { filterWidgets } = renderCard(lookerModel());

    expect(screen.queryByTestId('refresh-schedule')).not.toBeInTheDocument();
    expect(filterWidgets).toHaveBeenCalledWith([
      DetailPageWidgetKeys.REFRESH_SCHEDULE,
    ]);
  });
});
