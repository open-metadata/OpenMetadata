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
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { enUsT } from '../../../../test/unit/enUsTranslation';
import {
  getDaysLabel,
  getScheduleCadence,
  getScheduleZone,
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

// A Monday in winter, when London keeps UTC+00:00 and New York UTC-05:00.
const NOW = DateTime.fromISO('2026-12-21T10:33:00Z');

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

  it('lists every time in order, so a long schedule wraps instead of being cut short', () => {
    const schedule = dataRefresh({
      days: [
        Weekday.Monday,
        Weekday.Tuesday,
        Weekday.Wednesday,
        Weekday.Friday,
      ],
      times: ['21:00', '06:00', '12:00', '09:00', '18:00', '15:00'],
    });

    expect(cadence(schedule)).toBe(
      'Mon, Tue, Wed, Fri at 06:00, 09:00, 12:00, 15:00, 18:00, 21:00'
    );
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

describe('getScheduleZone', () => {
  it.each([
    ['Europe/London', 'UTC+00:00'],
    ['America/New_York', 'UTC-05:00'],
    ['Asia/Kolkata', 'UTC+05:30'],
  ])('labels set times in %s with its offset', (timezone, label) => {
    expect(
      getScheduleZone(
        dataRefresh({ days: EVERY_DAY, times: ['06:00'], timezone }),
        NOW
      )
    ).toEqual({ label, ianaId: timezone });
  });

  it('labels times by the zone the source reported when it has no IANA id', () => {
    expect(
      getScheduleZone(
        dataRefresh({
          times: ['06:00'],
          sourceTimezone: 'Arabian Standard Time',
        }),
        NOW
      )
    ).toEqual({ label: 'Arabian Standard Time' });
  });

  it('keeps a zone the browser does not know as it was given', () => {
    expect(
      getScheduleZone(
        dataRefresh({ times: ['06:00'], timezone: 'Mars/Olympus' }),
        NOW
      )
    ).toEqual({ label: 'Mars/Olympus' });
  });

  it.each([
    ['on an interval', cacheRefresh({ intervalMinutes: 60, timezone: 'UTC' })],
    ['without times', dataRefresh({ enabled: false, timezone: 'UTC' })],
    ['in no known zone', dataRefresh({ times: ['06:00'] })],
  ])('gives no zone for a schedule %s', (_, schedule) => {
    expect(getScheduleZone(schedule, NOW)).toBeUndefined();
  });
});

describe('getDaysLabel', () => {
  it.each([
    ['all seven days', EVERY_DAY, 'Every day'],
    ['Monday to Friday', EVERY_DAY.slice(0, 5), 'Monday to Friday'],
    [
      'two days, in week order',
      [Weekday.Thursday, Weekday.Monday],
      'Monday and Thursday',
    ],
    [
      'other days',
      [Weekday.Monday, Weekday.Tuesday, Weekday.Wednesday, Weekday.Friday],
      'Monday, Tuesday, Wednesday, and Friday',
    ],
  ])('names %s in full', (_, days, expected) => {
    expect(getDaysLabel(days, enUsT, 'en-US')).toBe(expected);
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
