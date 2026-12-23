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
import type { TFunction } from 'i18next';
import { isEmpty } from 'lodash';
import { DateTime, Info } from 'luxon';
import {
  RefreshSchedule,
  Weekday,
} from '../../../../generated/type/refreshSchedule';

export interface WeekdayChip {
  day: Weekday;
  label: string;
  isSet: boolean;
}

/** The zone a schedule's times are in, with the IANA id behind an offset label. */
export interface ScheduleZone {
  label: string;
  ianaId?: string;
}

/** Monday first, the order of the schema's enum and of Luxon's weekday numbers. */
export const WEEK: Weekday[] = [
  Weekday.Monday,
  Weekday.Tuesday,
  Weekday.Wednesday,
  Weekday.Thursday,
  Weekday.Friday,
  Weekday.Saturday,
  Weekday.Sunday,
];

const MINUTES_PER_HOUR = 60;

export const isUnscheduled = (schedule: RefreshSchedule) =>
  isEmpty(schedule.times) && !schedule.intervalMinutes;

const inWeekOrder = (days: Weekday[] = []) =>
  WEEK.filter((day) => days.includes(day));

const isExactly = (days: Weekday[], expected: Weekday[]) =>
  days.length === expected.length &&
  expected.every((day) => days.includes(day));

const joinList = (
  items: string[],
  locale: string,
  options: Intl.ListFormatOptions = { style: 'short', type: 'unit' }
) => new Intl.ListFormat(locale, options).format(items);

const getDaysText = (days: Weekday[], t: TFunction, locale: string) => {
  if (isExactly(days, WEEK)) {
    return t('label.every-day');
  }
  if (isExactly(days, WEEK.slice(0, 5))) {
    return t('label.weekday-plural');
  }
  if (isExactly(days, WEEK.slice(5))) {
    return t('label.weekend-plural');
  }
  const shortNames = Info.weekdays('short', { locale });

  return joinList(
    days.map((day) => shortNames[WEEK.indexOf(day)]),
    locale
  );
};

const getIntervalText = (minutes: number, t: TFunction) => {
  if (minutes === 1) {
    return t('label.every-minute');
  }
  if (minutes === MINUTES_PER_HOUR) {
    return t('label.every-hour');
  }

  return minutes % MINUTES_PER_HOUR === 0
    ? t('label.every-hour-count', { count: minutes / MINUTES_PER_HOUR })
    : t('label.every-minute-count', { count: minutes });
};

/**
 * When the schedule runs, as "Every day at 15:28" or "Every 15 min". Every
 * time is listed, so a long schedule wraps rather than hiding some.
 */
export const getScheduleCadence = (
  schedule: RefreshSchedule,
  t: TFunction,
  locale: string
) => {
  if (schedule.intervalMinutes) {
    return getIntervalText(schedule.intervalMinutes, t);
  }
  if (isEmpty(schedule.times)) {
    return t('label.not-scheduled');
  }
  const days = inWeekOrder(schedule.days);
  const times = joinList([...(schedule.times ?? [])].sort(), locale);

  return days.length
    ? t('label.days-at-times', { days: getDaysText(days, t, locale), times })
    : t('label.at-times', { times });
};

/** The days of the week strip read in full, as "Monday to Friday". */
export const getDaysLabel = (
  days: Weekday[] = [],
  t: TFunction,
  locale: string
) => {
  const ordered = inWeekOrder(days);

  if (isExactly(ordered, WEEK)) {
    return t('label.every-day');
  }
  if (isExactly(ordered, WEEK.slice(0, 5))) {
    return t('label.monday-to-friday');
  }
  const longNames = Info.weekdays('long', { locale });

  return joinList(
    ordered.map((day) => longNames[WEEK.indexOf(day)]),
    locale,
    { type: 'conjunction' }
  );
};

/**
 * The zone a schedule's set times are read in: its UTC offset, with the IANA
 * id kept for a tooltip, or the id as given when it is not one the browser
 * knows. Undefined for an interval, which runs whatever the zone, and when no
 * zone is known.
 */
export const getScheduleZone = (
  schedule: RefreshSchedule,
  now: DateTime = DateTime.now()
): ScheduleZone | undefined => {
  if (schedule.intervalMinutes || isEmpty(schedule.times)) {
    return undefined;
  }
  const local = schedule.timezone ? now.setZone(schedule.timezone) : undefined;

  if (local?.isValid) {
    return { label: local.toFormat("'UTC'ZZ"), ianaId: schedule.timezone };
  }
  const given = schedule.timezone ?? schedule.sourceTimezone;

  return given ? { label: given } : undefined;
};

/** The whole week, so each set day keeps its place; empty without days. */
export const getWeekdayChips = (
  schedule: RefreshSchedule,
  locale: string
): WeekdayChip[] => {
  const narrowNames = Info.weekdays('narrow', { locale });

  return isEmpty(schedule.days)
    ? []
    : WEEK.map((day, index) => ({
        day,
        label: narrowNames[index],
        isSet: Boolean(schedule.days?.includes(day)),
      }));
};
