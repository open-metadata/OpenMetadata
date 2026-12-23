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
  BadgeWithDot,
  Box,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { DateTime } from 'luxon';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ONE_MINUTE_IN_MILLISECOND } from '../../../../constants/constants';
import { DetailPageWidgetKeys } from '../../../../enums/CustomizeDetailPage.enum';
import { DashboardDataModel } from '../../../../generated/entity/data/dashboardDataModel';
import { usePollingEffect } from '../../../../hooks/usePollingEffect';
import { getFormattedDataAssetServiceType } from '../../../../utils/DataAssetServiceUtils';
import WidgetCard from '../../../common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { RefreshScheduleEntry } from '../RefreshScheduleEntry/RefreshScheduleEntry';
import { isUnscheduled } from '../RefreshScheduleEntry/RefreshScheduleEntry.utils';
import { RefreshScheduleFact } from '../RefreshScheduleFact/RefreshScheduleFact';
import {
  getLastRefreshFact,
  getNextRefreshFact,
  getRefreshStatus,
  isRefreshCardShown,
  RefreshStatus,
} from './RefreshScheduleCard.utils';

const STATUS_BADGES: Partial<
  Record<RefreshStatus, { color: 'success' | 'gray'; label: string }>
> = {
  on: { color: 'success', label: 'label.schedule-on' },
  off: { color: 'gray', label: 'label.schedule-off' },
};

export const RefreshScheduleCard = () => {
  const { data, filterWidgets } = useGenericContext<DashboardDataModel>();
  const { t } = useTranslation();
  const isShown = isRefreshCardShown(data);
  const [now, setNow] = useState(() => DateTime.now());

  // The next refresh is read off the clock, so a page left open would
  // otherwise keep naming a run that has already passed.
  usePollingEffect(() => setNow(DateTime.now()), {
    enabled: isShown,
    intervalMs: ONE_MINUTE_IN_MILLISECOND,
  });

  useEffect(() => {
    if (!isShown) {
      filterWidgets?.([DetailPageWidgetKeys.REFRESH_SCHEDULE]);
    }
  }, [isShown, filterWidgets]);

  if (!isShown) {
    return null;
  }

  const schedules = data.refreshSchedules ?? [];
  const scheduled = schedules.filter((schedule) => !isUnscheduled(schedule));
  const source = getFormattedDataAssetServiceType(data.serviceType ?? '');
  const lastRefresh = getLastRefreshFact(data);
  const badge = STATUS_BADGES[getRefreshStatus(schedules)];
  const nextRefresh = getNextRefreshFact(
    schedules,
    { source, hasLastRefresh: lastRefresh !== undefined },
    t,
    now
  );

  return (
    <WidgetCard
      dataTestId="refresh-schedule"
      headerActions={
        badge && (
          <BadgeWithDot color={badge.color} size="sm" type="pill-color">
            {t(badge.label)}
          </BadgeWithDot>
        )
      }
      title={t('label.refresh-schedule')}>
      <Box direction="col" gap={4}>
        {nextRefresh && (
          <Card
            color={nextRefresh.color}
            data-testid="next-refresh"
            variant="muted">
            <Box className="tw:p-3" direction="col">
              <Typography color="secondary" size="text-xs">
                {t('label.next-refresh')}
              </Typography>
              <Typography
                className="tw:mt-0.5"
                color={nextRefresh.color === 'brand' ? 'brand' : undefined}
                size="text-md"
                weight="semibold">
                {nextRefresh.value}
              </Typography>
              <Typography color="secondary" size="text-xs">
                {nextRefresh.hint}
              </Typography>
            </Box>
          </Card>
        )}
        {(scheduled.length > 0 || lastRefresh) && (
          <Box className="tw:px-3" direction="col" gap={4}>
            {scheduled.map((schedule) => (
              <RefreshScheduleEntry
                key={JSON.stringify(schedule)}
                schedule={schedule}
              />
            ))}
            {lastRefresh && (
              <RefreshScheduleFact
                dataTestId="last-successful-refresh"
                label={t('label.last-successful-refresh')}
                tooltip={lastRefresh.hint}
                value={lastRefresh.value}
              />
            )}
          </Box>
        )}
      </Box>
    </WidgetCard>
  );
};
