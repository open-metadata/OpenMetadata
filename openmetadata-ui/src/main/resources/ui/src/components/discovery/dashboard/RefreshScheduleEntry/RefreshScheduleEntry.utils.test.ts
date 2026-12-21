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
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { enUsT } from '../../../../test/unit/enUsTranslation';
import {
  getScheduleBadge,
  getScheduleCadence,
  getScheduleDetail,
  getWeekdayChips,
} from './RefreshScheduleEntry.utils';

const EVERY_DAY = [
  Weekday.Monday,
  Weekday.Tuesday,
  Weekday.Wednesday,
  Weekday.Thursday,
  Weekday.Friday,
  Weekday.Saturday,
  Weekday.Sunday,
];

const dataRefresh = (schedule: Partial<RefreshSchedule>): RefreshSchedule => ({
  kind: RefreshScheduleKind.DataRefresh,
  ...schedule,
});

const cacheRefresh = (schedule: Partial<RefreshSchedule>): RefreshSchedule => ({
  kind: RefreshScheduleKind.CacheRefresh,
  ...schedule,
});

const cadence = (schedule: RefreshSchedule) =>
  getScheduleCadence(schedule, enUsT, 'en-US');

const detail = (schedule: RefreshSchedule) =>
  getScheduleDetail(schedule, 'Power BI', enUsT);

describe('getScheduleCadence', () => {
  it.each([
    ['all seven days', EVERY_DAY, 'Every day at 15:28'],
    ['Monday to Friday', EVERY_DAY.slice(0, 5), 'Weekdays at 15:28'],
    ['Saturday and Sunday', EVERY_DAY.slice(5), 'Weekends at 15:28'],
    [
      'other days, in week order',
      [Weekday.Friday, Weekday.Monday, Weekday.Wednesday],
      'Mon, Wed, Fri at 15:28',
    ],
  ])('names %s', (_, days, expected) => {
    expect(cadence(dataRefresh({ days, times: ['15:28'] }))).toBe(expected);
  });

  it('lists up to three times in order and counts the rest', () => {
    const schedule = dataRefresh({
      days: EVERY_DAY,
      times: ['23:00', '06:00', '00:30', '12:00', '18:00'],
    });

    expect(cadence(schedule)).toBe(
      'Every day at 00:30, 06:00, 12:00 and 2 more'
    );
  });

  it('lists two times without a count', () => {
    expect(
      cadence(dataRefresh({ days: EVERY_DAY, times: ['14:30', '02:00'] }))
    ).toBe('Every day at 02:00, 14:30');
  });

  it('gives only the times when the source sets no days', () => {
    expect(cadence(dataRefresh({ times: ['02:00'] }))).toBe('At 02:00');
  });

  it.each([
    [1, 'Every minute'],
    [15, 'Every 15 min'],
    [90, 'Every 90 min'],
    [60, 'Every hour'],
    [480, 'Every 8 hours'],
  ])('reads an interval of %i minutes as "%s"', (intervalMinutes, expected) => {
    expect(cadence(cacheRefresh({ intervalMinutes }))).toBe(expected);
  });

  it('reads the interval when a schedule also lists times', () => {
    expect(
      cadence(
        cacheRefresh({ intervalMinutes: 30, days: EVERY_DAY, times: ['02:00'] })
      )
    ).toBe('Every 30 min');
  });

  it('reads a schedule with no times or interval as not scheduled', () => {
    expect(cadence(dataRefresh({ enabled: false }))).toBe('Not scheduled');
  });
});

describe('getScheduleDetail', () => {
  it('labels a running schedule with its time zone', () => {
    expect(
      detail(
        dataRefresh({
          enabled: true,
          days: EVERY_DAY,
          times: ['15:28'],
          timezone: 'UTC',
        })
      )
    ).toBe('UTC · scheduled refresh');
  });

  it('says a switched-off schedule is paused at the source', () => {
    expect(
      detail(
        dataRefresh({
          enabled: false,
          days: EVERY_DAY,
          times: ['02:00'],
          timezone: 'Asia/Kolkata',
        })
      )
    ).toBe('Asia/Kolkata · scheduled refresh, paused in Power BI');
  });

  it('falls back to the zone the source reported when it has no IANA id', () => {
    expect(
      detail(
        dataRefresh({
          enabled: true,
          days: EVERY_DAY,
          times: ['02:00'],
          sourceTimezone: 'Arabian Standard Time',
        })
      )
    ).toBe('Arabian Standard Time · scheduled refresh');
  });

  it('leaves the line out when no time zone is known', () => {
    expect(
      detail(dataRefresh({ enabled: true, days: EVERY_DAY, times: ['02:00'] }))
    ).toBeUndefined();
  });

  it('labels a cache refresh at set times', () => {
    expect(
      detail(
        cacheRefresh({ days: EVERY_DAY, times: ['23:30'], timezone: 'UTC' })
      )
    ).toBe('UTC · query cache refresh');
  });

  it('explains an interval cache refresh without a time zone', () => {
    expect(detail(cacheRefresh({ intervalMinutes: 60, timezone: 'UTC' }))).toBe(
      'Query cache · data stays in the source'
    );
  });

  it('says nothing is scheduled at the source', () => {
    expect(detail(dataRefresh({ enabled: false, timezone: 'UTC' }))).toBe(
      'No scheduled refresh is on in Power BI'
    );
  });
});

describe('getScheduleBadge', () => {
  const times = { days: EVERY_DAY, times: ['02:00'] };

  it.each([
    ['on', dataRefresh({ ...times, enabled: true }), 'on'],
    ['off', dataRefresh({ ...times, enabled: false }), 'off'],
    ['a cache refresh', cacheRefresh(times), 'cache'],
    [
      'a switched-off cache refresh',
      cacheRefresh({ ...times, enabled: false }),
      'off',
    ],
  ])('marks %s', (_, schedule, expected) => {
    expect(getScheduleBadge(schedule)).toBe(expected);
  });

  it('shows no on/off state the source does not report', () => {
    expect(getScheduleBadge(dataRefresh(times))).toBeUndefined();
  });

  it('shows no state for a schedule with nothing to run', () => {
    expect(getScheduleBadge(dataRefresh({ enabled: true }))).toBeUndefined();
  });
});

describe('getWeekdayChips', () => {
  it('lists the whole week from Monday and marks the days that are set', () => {
    const chips = getWeekdayChips(
      dataRefresh({ days: [Weekday.Wednesday, Weekday.Monday] }),
      'en-US'
    );

    expect(chips.map(({ label }) => label)).toEqual([
      'M',
      'T',
      'W',
      'T',
      'F',
      'S',
      'S',
    ]);
    expect(chips.filter(({ isSet }) => isSet).map(({ day }) => day)).toEqual([
      Weekday.Monday,
      Weekday.Wednesday,
    ]);
  });

  it('shows no week when the source sets no days', () => {
    expect(
      getWeekdayChips(cacheRefresh({ intervalMinutes: 15 }), 'en-US')
    ).toEqual([]);
  });
});
