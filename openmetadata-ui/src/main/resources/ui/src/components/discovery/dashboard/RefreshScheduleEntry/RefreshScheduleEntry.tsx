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
import { Box, Tooltip } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { useTranslation } from 'react-i18next';
import {
  RefreshSchedule,
  RefreshScheduleKind,
} from '../../../../generated/type/refreshSchedule';
import { RefreshScheduleFact } from '../RefreshScheduleFact/RefreshScheduleFact';
import {
  getDaysLabel,
  getScheduleCadence,
  getScheduleZone,
  getWeekdayChips,
} from './RefreshScheduleEntry.utils';

interface RefreshScheduleEntryProps {
  schedule: RefreshSchedule;
}

/** A schedule's row on the Refresh card: what it refreshes, when, and on which days. */
export const RefreshScheduleEntry = ({
  schedule,
}: RefreshScheduleEntryProps) => {
  const { t, i18n } = useTranslation();
  const isCache = schedule.kind === RefreshScheduleKind.CacheRefresh;
  const isRunning = schedule.enabled !== false;
  const kind = isCache ? t('label.query-cache') : t('label.schedule');
  const zone = getScheduleZone(schedule);
  const chips = getWeekdayChips(schedule, i18n.language);
  const daysLabel = getDaysLabel(schedule.days, t, i18n.language);

  return (
    <RefreshScheduleFact
      dataTestId="refresh-schedule-entry"
      label={
        zone ? (
          <>
            {kind}
            {' · '}
            {zone.ianaId ? (
              <Tooltip excludeTriggerFromTabOrder title={zone.ianaId}>
                <span>{zone.label}</span>
              </Tooltip>
            ) : (
              zone.label
            )}
          </>
        ) : (
          kind
        )
      }
      tooltip={isCache ? t('message.data-stays-in-source') : undefined}
      value={getScheduleCadence(schedule, t, i18n.language)}>
      {chips.length > 0 && (
        // The cadence already names the days, so screen readers skip the strip.
        <Tooltip
          excludeTriggerFromTabOrder
          title={daysLabel}
          triggerClassName="tw:mt-2 tw:block">
          <Box aria-hidden data-testid="refresh-schedule-days" gap={1}>
            {chips.map(({ day, label, isSet }) => (
              <span
                className={classNames(
                  'tw:flex tw:h-5 tw:flex-1 tw:items-center tw:justify-center tw:rounded tw:text-xs',
                  {
                    'tw:bg-secondary tw:text-tertiary': !isSet,
                    'tw:bg-utility-brand-100 tw:font-semibold tw:text-utility-brand-700':
                      isSet && isRunning,
                    'tw:bg-quaternary tw:font-semibold tw:text-primary':
                      isSet && !isRunning,
                  }
                )}
                data-set={isSet}
                key={day}>
                {label}
              </span>
            ))}
          </Box>
        </Tooltip>
      )}
    </RefreshScheduleFact>
  );
};
