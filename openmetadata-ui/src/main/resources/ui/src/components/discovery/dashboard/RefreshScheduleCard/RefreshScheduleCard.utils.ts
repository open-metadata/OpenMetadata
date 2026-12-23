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
import { isRecordedLifeCycleTimestamp } from '../../../../utils/DataAssetsHeader.utils';
import {
  customFormatDateTime,
  getRelativeTime,
} from '../../../../utils/date-time/DateTimeUtils';
import {
  isUnscheduled,
  WEEK,
} from '../RefreshScheduleEntry/RefreshScheduleEntry.utils';

/** A value on the card and the line or tooltip that explains it. */
export interface RefreshFact {
  value: string;
  hint: string;
}

/** The Next refresh panel, tinted brand while a refresh is due and warning when nothing was reported. */
export interface NextRefreshFact extends RefreshFact {
  color: 'brand' | 'secondary' | 'warning';
}

/**
 * Whether the model refreshes: "on" while a schedule runs, "off" when every
 * schedule with a time or interval is switched off, "not-scheduled" when none
 * has one, and "not-reported" when the source sent no schedule at all.
 */
export type RefreshStatus = 'on' | 'off' | 'not-scheduled' | 'not-reported';

// Today plus a full week, so a weekly time that already passed today is
// found on the same weekday next week.
const DAYS_TO_SCAN = 8;

// The next refresh is at most a week away, so its date leaves out the year.
const NEXT_REFRESH_FORMAT = "MMM dd, hh:mm a 'UTC'ZZ";
const REFRESHED_AT_FORMAT = "MMM dd, yyyy, hh:mm a 'UTC'ZZ";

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

export const getRefreshStatus = (
  schedules: RefreshSchedule[] = []
): RefreshStatus => {
  const scheduled = schedules.filter((schedule) => !isUnscheduled(schedule));

  if (isEmpty(schedules)) {
    return 'not-reported';
  }
  if (isEmpty(scheduled)) {
    return 'not-scheduled';
  }

  return scheduled.every((schedule) => schedule.enabled === false)
    ? 'off'
    : 'on';
};

/**
 * What the Next refresh panel says: how long until the soonest refresh and
 * when it is in the viewer's zone, or why there is none. Undefined while a
 * schedule runs at no time that can be named, such as on an interval, which
 * hides the panel.
 */
export const getNextRefreshFact = (
  schedules: RefreshSchedule[],
  { source, hasLastRefresh }: { source: string; hasLastRefresh: boolean },
  t: TFunction,
  now: DateTime = DateTime.now()
): NextRefreshFact | undefined => {
  switch (getRefreshStatus(schedules)) {
    case 'not-reported':
      return {
        value: t('label.not-reported'),
        // A last refresh read without a schedule is refresh data all the same.
        hint: hasLastRefresh
          ? t('message.refresh-schedule-not-reported', { source })
          : t('message.refresh-schedule-no-refresh-data', { source }),
        color: 'warning',
      };
    case 'not-scheduled':
      return {
        value: t('label.not-scheduled'),
        hint: t('message.refresh-schedule-not-scheduled', { source }),
        color: 'secondary',
      };
    case 'off':
      return {
        value: t('label.paused'),
        hint: t('message.refresh-schedule-turned-off', { source }),
        color: 'secondary',
      };
    default: {
      const next = getNextRefresh(schedules, now)?.toMillis();

      return next === undefined
        ? undefined
        : {
            value: getRelativeTime(next),
            hint: customFormatDateTime(next, NEXT_REFRESH_FORMAT),
            color: 'brand',
          };
    }
  }
};

/**
 * How long ago the source last completed a refresh, and exactly when. Only
 * Power BI records lifeCycle.updated from completed refreshes; other
 * connectors store edit times there.
 */
export const getLastRefreshFact = ({
  dataModelType,
  lifeCycle,
}: DashboardDataModel): RefreshFact | undefined => {
  const timestamp = lifeCycle?.updated?.timestamp;

  return dataModelType === DataModelType.PowerBIDataModel &&
    isRecordedLifeCycleTimestamp(timestamp)
    ? {
        value: getRelativeTime(timestamp),
        hint: customFormatDateTime(timestamp, REFRESHED_AT_FORMAT),
      }
    : undefined;
};
