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
import { isEmpty, minBy, range } from 'lodash';
import { DateTime } from 'luxon';
import {
  DashboardDataModel,
  DataModelType,
} from '../../../../generated/entity/data/dashboardDataModel';
import { RefreshSchedule } from '../../../../generated/type/refreshSchedule';
import {
  formatDateTime,
  getRelativeTime,
} from '../../../../utils/date-time/DateTimeUtils';
import { WEEK } from '../RefreshScheduleEntry/RefreshScheduleEntry.utils';

/** A labelled fact on the card: a value and an optional second line. */
export interface RefreshFact {
  value: string;
  hint?: string;
}

// Today plus a full week, so a weekly time that already passed today is
// found on the same weekday next week.
const DAYS_TO_SCAN = 8;

/**
 * Power BI semantic models always show the card, so a model whose schedule
 * Power BI did not report reads "Not reported"; other models show it only
 * once their connector reports a schedule.
 * ADR:2026-12-21-data-models-carry-source-refresh-schedules
 */
export const isRefreshCardShown = (dataModel: DashboardDataModel) =>
  dataModel.dataModelType === DataModelType.PowerBIDataModel ||
  !isEmpty(dataModel.refreshSchedules);

const runsOf = (schedule: RefreshSchedule, now: DateTime) => {
  const today = now.setZone(schedule.timezone).startOf('day');
  const days = schedule.days ?? [];

  return range(DAYS_TO_SCAN).flatMap((offset) => {
    const day = today.plus({ days: offset });

    return days.includes(WEEK[day.weekday - 1])
      ? (schedule.times ?? []).map((time) => {
          const [hour, minute] = time.split(':').map(Number);

          return day.set({ hour, minute });
        })
      : [];
  });
};

const hasSetTimes = (schedule: RefreshSchedule) =>
  !isEmpty(schedule.days) && !isEmpty(schedule.times);

const hasKnownZone = (schedule: RefreshSchedule, now: DateTime) =>
  Boolean(schedule.timezone) && now.setZone(schedule.timezone).isValid;

const nextRunOf = (schedule: RefreshSchedule, now: DateTime) => {
  const canRun =
    schedule.enabled !== false &&
    !schedule.intervalMinutes &&
    hasKnownZone(schedule, now) &&
    hasSetTimes(schedule);

  return canRun
    ? minBy(
        runsOf(schedule, now).filter((run) => run.toMillis() > now.toMillis()),
        (run) => run.toMillis()
      )
    : undefined;
};

/**
 * The soonest set time across the schedules that run, read in each
 * schedule's own IANA zone. Schedules on an interval, whose cadence shows the
 * interval in place of any set times, or whose zone is not an IANA id, have no
 * time that can be named.
 */
export const getNextRefresh = (
  schedules: RefreshSchedule[] = [],
  now: DateTime = DateTime.now()
): DateTime | undefined =>
  minBy(
    schedules.flatMap((schedule) => nextRunOf(schedule, now) ?? []),
    (run) => run.toMillis()
  );

/** Every schedule is switched off, and at least one has times it would run at. */
export const isEveryScheduleOff = (schedules: RefreshSchedule[] = []) =>
  schedules.some((schedule) => !isEmpty(schedule.times)) &&
  schedules.every((schedule) => schedule.enabled === false);

/**
 * The soonest refresh in the viewer's own time, or "None" when every schedule
 * is off; undefined when no time can be named, which hides the section.
 */
export const getNextRefreshFact = (
  schedules: RefreshSchedule[],
  t: TFunction,
  now: DateTime = DateTime.now()
): RefreshFact | undefined => {
  const next = getNextRefresh(schedules, now)?.toMillis();

  if (next !== undefined) {
    return { value: formatDateTime(next), hint: getRelativeTime(next) };
  }

  return isEveryScheduleOff(schedules)
    ? { value: t('message.refresh-schedule-none-while-off') }
    : undefined;
};

/** When the source last completed a refresh, or why that is not known. */
export const getLastRefreshFact = (
  timestamp: number | undefined,
  source: string,
  t: TFunction
): RefreshFact =>
  timestamp === undefined
    ? {
        value: t('label.not-available'),
        hint: t('message.last-successful-refresh-not-available', { source }),
      }
    : { value: formatDateTime(timestamp), hint: getRelativeTime(timestamp) };
