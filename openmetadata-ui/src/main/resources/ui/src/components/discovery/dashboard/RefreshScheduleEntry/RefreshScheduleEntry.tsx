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
  Badge,
  BadgeWithDot,
  Box,
  Typography,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { useTranslation } from 'react-i18next';
import { RefreshSchedule } from '../../../../generated/type/refreshSchedule';
import {
  getScheduleBadge,
  getScheduleCadence,
  getScheduleDetail,
  getWeekdayChips,
} from './RefreshScheduleEntry.utils';

interface RefreshScheduleEntryProps {
  schedule: RefreshSchedule;
  /** Display name of the source, such as "Power BI". */
  source: string;
}

export const RefreshScheduleEntry = ({
  schedule,
  source,
}: RefreshScheduleEntryProps) => {
  const { t, i18n } = useTranslation();
  const badge = getScheduleBadge(schedule);
  const detail = getScheduleDetail(schedule, source, t);
  const chips = getWeekdayChips(schedule, i18n.language);

  return (
    <Box data-testid="refresh-schedule-entry" direction="col" gap={1}>
      <Box align="start" gap={2} justify="between">
        <Typography size="text-md" weight="semibold">
          {getScheduleCadence(schedule, t, i18n.language)}
        </Typography>
        {badge === 'on' && (
          <BadgeWithDot color="success" size="sm" type="pill-color">
            {t('label.schedule-on')}
          </BadgeWithDot>
        )}
        {badge === 'off' && (
          <BadgeWithDot color="gray" size="sm" type="pill-color">
            {t('label.schedule-off')}
          </BadgeWithDot>
        )}
        {badge === 'cache' && (
          <Badge color="gray" size="sm" type="color">
            {t('label.cache')}
          </Badge>
        )}
      </Box>
      {detail && (
        <Typography color="secondary" size="text-sm">
          {detail}
        </Typography>
      )}
      {chips.length > 0 && (
        // The cadence line already names the days; the week strip only
        // shows where they fall.
        <ul
          aria-hidden
          className="tw:mt-1 tw:flex tw:gap-1"
          data-testid="refresh-schedule-days">
          {chips.map(({ day, label, isSet }) => (
            <li
              className={classNames(
                'tw:flex tw:size-6 tw:items-center tw:justify-center tw:rounded-full tw:border tw:text-xs tw:font-medium',
                {
                  'tw:border-utility-brand-200 tw:bg-utility-brand-50 tw:text-utility-brand-700':
                    isSet && badge !== 'off',
                  'tw:border-utility-gray-200 tw:bg-utility-gray-50 tw:text-utility-gray-700':
                    isSet && badge === 'off',
                  'tw:border-secondary tw:text-quaternary': !isSet,
                }
              )}
              data-set={isSet}
              key={day}>
              {label}
            </li>
          ))}
        </ul>
      )}
    </Box>
  );
};
