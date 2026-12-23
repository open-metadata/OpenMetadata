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
import { DateTime, Settings, Zone } from 'luxon';
import {
  DashboardDataModel,
  DataModelType,
} from '../../../../generated/entity/data/dashboardDataModel';
import {
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { enUsT } from '../../../../test/unit/enUsTranslation';
import {
  getLastRefreshFact,
  getNextRefresh,
  getNextRefreshFact,
  getRefreshStatus,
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

const hourlyCache: RefreshSchedule = {
  kind: RefreshScheduleKind.CacheRefresh,
  intervalMinutes: 60,
};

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

describe('getRefreshStatus', () => {
  const off = dataRefresh({ enabled: false, times: ['02:00'] });

  it.each([
    ['not-reported', 'no schedules were reported', undefined],
    ['not-reported', 'the list is empty', []],
    [
      'not-scheduled',
      'no schedule has a time or interval',
      [dataRefresh({ enabled: false })],
    ],
    ['off', 'every schedule is switched off', [off]],
    ['on', 'a schedule runs', [dataRefresh({ times: ['02:00'] })]],
    ['on', 'a cache refresh with no on/off switch runs', [hourlyCache]],
    ['on', 'one of several runs', [off, hourlyCache]],
  ])('is "%s" when %s', (expected, _, schedules) => {
    expect(getRefreshStatus(schedules)).toBe(expected);
  });
});

describe('getNextRefreshFact', () => {
  let zone: Zone;
  let now: () => number;

  const fact = (schedules: RefreshSchedule[], hasLastRefresh = false) =>
    getNextRefreshFact(
      schedules,
      { source: 'Power BI', hasLastRefresh },
      enUsT,
      NOW
    );

  beforeEach(() => {
    zone = Settings.defaultZone;
    now = Settings.now;
    Settings.defaultZone = 'UTC';
    Settings.now = () => NOW.toMillis();
  });

  afterEach(() => {
    Settings.defaultZone = zone;
    Settings.now = now;
  });

  it('counts down to the next refresh and gives its time in the viewer’s zone', () => {
    expect(fact([dataRefresh({ times: ['15:28'] })])).toEqual({
      value: 'in 4 hours',
      hint: 'Dec 21, 03:28 PM UTC+00:00',
      color: 'brand',
    });
  });

  it('names no refresh while the only one that runs is on an interval', () => {
    expect(fact([hourlyCache])).toBeUndefined();
  });

  it('says a switched-off schedule is paused at the source', () => {
    expect(fact([dataRefresh({ enabled: false, times: ['02:00'] })])).toEqual({
      value: 'Paused',
      hint: 'Turned off in Power BI',
      color: 'secondary',
    });
  });

  it('says nothing is scheduled at the source', () => {
    expect(fact([dataRefresh({ enabled: false })])).toEqual({
      value: 'Not scheduled',
      hint: 'No scheduled refresh in Power BI',
      color: 'secondary',
    });
  });

  it('says the source sent no refresh data', () => {
    expect(fact([])).toEqual({
      value: 'Not reported',
      hint: 'No refresh data from Power BI',
      color: 'warning',
    });
  });

  it('says only the schedule is missing when a last refresh was read', () => {
    expect(fact([], true)).toEqual({
      value: 'Not reported',
      hint: 'No refresh schedule from Power BI',
      color: 'warning',
    });
  });
});

describe('getLastRefreshFact', () => {
  const refreshedAt = (
    timestamp: number,
    dataModelType = DataModelType.PowerBIDataModel
  ) =>
    ({
      dataModelType,
      lifeCycle: { updated: { timestamp } },
    } as DashboardDataModel);
  let zone: Zone;
  let now: () => number;

  beforeEach(() => {
    zone = Settings.defaultZone;
    now = Settings.now;
    Settings.defaultZone = 'UTC';
    Settings.now = () => NOW.toMillis();
  });

  afterEach(() => {
    Settings.defaultZone = zone;
    Settings.now = now;
  });

  it('gives the time since the refresh, and the exact time with its year', () => {
    expect(
      getLastRefreshFact(refreshedAt(NOW.minus({ hours: 3 }).toMillis()))
    ).toEqual({
      value: '3 hours ago',
      hint: 'Dec 21, 2026, 07:33 AM UTC+00:00',
    });
  });

  it('gives nothing when no refresh was read', () => {
    expect(
      getLastRefreshFact({
        dataModelType: DataModelType.PowerBIDataModel,
      } as DashboardDataModel)
    ).toBeUndefined();
  });

  it('ignores the update time of other connectors, which is an edit time', () => {
    expect(
      getLastRefreshFact(
        refreshedAt(NOW.toMillis(), DataModelType.LookMlExplore)
      )
    ).toBeUndefined();
  });
});
