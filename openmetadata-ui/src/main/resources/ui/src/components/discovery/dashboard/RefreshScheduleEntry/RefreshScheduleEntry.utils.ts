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
import { Info } from 'luxon';
import {
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';

export type ScheduleBadge = 'on' | 'off' | 'cache';

export interface WeekdayChip {
  day: Weekday;
  label: string;
  isSet: boolean;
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

const MAX_LISTED_TIMES = 3;
const MINUTES_PER_HOUR = 60;

export const isUnscheduled = (schedule: RefreshSchedule) =>
  isEmpty(schedule.times) && !schedule.intervalMinutes;

const inWeekOrder = (days: Weekday[] = []) =>
  WEEK.filter((day) => days.includes(day));

const isExactly = (days: Weekday[], expected: Weekday[]) =>
  days.length === expected.length &&
  expected.every((day) => days.includes(day));

const joinList = (items: string[], locale: string) =>
  new Intl.ListFormat(locale, { style: 'short', type: 'unit' }).format(items);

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

const getTimesText = (times: string[], t: TFunction, locale: string) => {
  const sorted = [...times].sort();
  const listed = joinList(sorted.slice(0, MAX_LISTED_TIMES), locale);
  const hidden = sorted.length - MAX_LISTED_TIMES;

  return hidden > 0
    ? t('message.text-and-count-more', { text: listed, count: hidden })
    : listed;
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

/** The badge beside a schedule: whether it runs, or that it refreshes a cache. */
export const getScheduleBadge = (
  schedule: RefreshSchedule
): ScheduleBadge | undefined => {
  if (isUnscheduled(schedule)) {
    return undefined;
  }
  if (schedule.enabled === false) {
    return 'off';
  }
  if (schedule.kind === RefreshScheduleKind.CacheRefresh) {
    return 'cache';
  }

  return schedule.enabled ? 'on' : undefined;
};

/** When the schedule runs, as "Every day at 15:28" or "Every 15 min". */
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
  const times = getTimesText(schedule.times ?? [], t, locale);

  return days.length
    ? t('label.days-at-times', { days: getDaysText(days, t, locale), times })
    : t('label.at-times', { times });
};

/**
 * The line under the cadence: the time zone the times are in, and what the
 * schedule does. Undefined when set times have no known zone, since they
 * could then be read as the viewer's own.
 */
export const getScheduleDetail = (
  schedule: RefreshSchedule,
  source: string,
  t: TFunction
) => {
  const zone = schedule.timezone ?? schedule.sourceTimezone;
  const isCache = schedule.kind === RefreshScheduleKind.CacheRefresh;

  if (isUnscheduled(schedule)) {
    return t('message.refresh-schedule-not-scheduled', { source });
  }
  if (isCache && schedule.intervalMinutes) {
    return t('message.refresh-schedule-cache-interval');
  }
  if (!zone) {
    return undefined;
  }
  if (isCache) {
    return t('message.refresh-schedule-zone-cache', { zone });
  }

  return schedule.enabled === false
    ? t('message.refresh-schedule-zone-paused', { zone, source })
    : t('message.refresh-schedule-zone-scheduled', { zone });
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
