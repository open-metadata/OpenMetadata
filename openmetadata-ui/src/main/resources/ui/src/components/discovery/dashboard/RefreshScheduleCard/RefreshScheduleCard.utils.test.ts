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
import { DateTime } from 'luxon';
import {
  DashboardDataModel,
  DataModelType,
} from '../../../../generated/entity/data/dashboardDataModel';
import {
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import {
  getNextRefresh,
  isEveryScheduleOff,
  isRefreshCardShown,
} from './RefreshScheduleCard.utils';

const EVERY_DAY = Object.values(Weekday);

// A Monday.
const NOW = DateTime.fromISO('2026-12-21T10:33:00Z');

const dataRefresh = (schedule: Partial<RefreshSchedule>): RefreshSchedule => ({
  kind: RefreshScheduleKind.DataRefresh,
  enabled: true,
  timezone: 'UTC',
  days: EVERY_DAY,
  ...schedule,
});

const nextRefreshAt = (schedules: RefreshSchedule[]) =>
  getNextRefresh(schedules, NOW)?.toUTC().toISO({ suppressMilliseconds: true });

describe('isRefreshCardShown', () => {
  const model = (fields: Partial<DashboardDataModel>) =>
    fields as DashboardDataModel;

  it('shows the card on every Power BI semantic model', () => {
    expect(
      isRefreshCardShown(
        model({ dataModelType: DataModelType.PowerBIDataModel })
      )
    ).toBe(true);
  });

  it('shows the card on another model that reports a schedule', () => {
    expect(
      isRefreshCardShown(
        model({
          dataModelType: DataModelType.LookMlExplore,
          refreshSchedules: [dataRefresh({ times: ['02:00'] })],
        })
      )
    ).toBe(true);
  });

  it.each([
    ['no schedules', undefined],
    ['an empty list', []],
  ])('hides the card on another model with %s', (_, refreshSchedules) => {
    expect(
      isRefreshCardShown(
        model({ dataModelType: DataModelType.LookMlExplore, refreshSchedules })
      )
    ).toBe(false);
  });
});

describe('getNextRefresh', () => {
  it('finds a refresh later today', () => {
    expect(nextRefreshAt([dataRefresh({ times: ['15:28'] })])).toBe(
      '2026-12-21T15:28:00Z'
    );
  });

  it('moves to tomorrow once today’s times have passed', () => {
    expect(nextRefreshAt([dataRefresh({ times: ['02:00'] })])).toBe(
      '2026-12-22T02:00:00Z'
    );
  });

  it('waits a week for a weekly time that passed today', () => {
    expect(
      nextRefreshAt([dataRefresh({ days: [Weekday.Monday], times: ['09:00'] })])
    ).toBe('2026-12-28T09:00:00Z');
  });

  it('reads days and times in the schedule’s own time zone', () => {
    // Tuesday 02:00 in Kolkata is Monday 20:30 UTC.
    expect(
      nextRefreshAt([
        dataRefresh({
          days: [Weekday.Tuesday],
          times: ['02:00'],
          timezone: 'Asia/Kolkata',
        }),
      ])
    ).toBe('2026-12-21T20:30:00Z');
  });

  it('takes the earliest refresh across schedules', () => {
    expect(
      nextRefreshAt([
        dataRefresh({ times: ['23:00'] }),
        dataRefresh({
          kind: RefreshScheduleKind.CacheRefresh,
          enabled: undefined,
          times: ['18:00'],
        }),
      ])
    ).toBe('2026-12-21T18:00:00Z');
  });

  it.each([
    ['switched off', dataRefresh({ enabled: false, times: ['15:28'] })],
    [
      'in a zone with no IANA id',
      dataRefresh({
        timezone: undefined,
        sourceTimezone: 'Arabian Standard Time',
        times: ['15:28'],
      }),
    ],
    [
      'in a zone the browser does not know',
      dataRefresh({ timezone: 'Mars/Olympus', times: ['15:28'] }),
    ],
    ['without days', dataRefresh({ days: undefined, times: ['15:28'] })],
    ['without times', dataRefresh({})],
    [
      'on an interval, even with set times',
      dataRefresh({ intervalMinutes: 60, times: ['15:28'] }),
    ],
  ])('finds none for a schedule %s', (_, schedule) => {
    expect(getNextRefresh([schedule], NOW)).toBeUndefined();
  });
});

describe('isEveryScheduleOff', () => {
  const off = dataRefresh({ enabled: false, times: ['02:00'] });

  it('is true when every schedule with times is switched off', () => {
    expect(isEveryScheduleOff([off])).toBe(true);
  });

  it.each([
    ['one is on', [off, dataRefresh({ times: ['03:00'] })]],
    [
      'an interval cache refresh still runs',
      [
        off,
        dataRefresh({
          kind: RefreshScheduleKind.CacheRefresh,
          enabled: undefined,
          intervalMinutes: 60,
        }),
      ],
    ],
    ['nothing is scheduled', [dataRefresh({ enabled: false })]],
    ['there are no schedules', []],
  ])('is false when %s', (_, schedules) => {
    expect(isEveryScheduleOff(schedules)).toBe(false);
  });
});
