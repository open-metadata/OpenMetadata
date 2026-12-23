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
import { Box, Divider, Typography } from '@openmetadata/ui-core-components';
import { DateTime } from 'luxon';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ONE_MINUTE_IN_MILLISECOND } from '../../../../constants/constants';
import { DetailPageWidgetKeys } from '../../../../enums/CustomizeDetailPage.enum';
import {
  DashboardDataModel,
  DataModelType,
} from '../../../../generated/entity/data/dashboardDataModel';
import { usePollingEffect } from '../../../../hooks/usePollingEffect';
import { getFormattedDataAssetServiceType } from '../../../../utils/DataAssetServiceUtils';
import { isRecordedLifeCycleTimestamp } from '../../../../utils/DataAssetsHeader.utils';
import WidgetCard from '../../../common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { RefreshScheduleEntry } from '../RefreshScheduleEntry/RefreshScheduleEntry';
import { RefreshScheduleFact } from '../RefreshScheduleFact/RefreshScheduleFact';
import {
  getLastRefreshFact,
  getNextRefreshFact,
  isRefreshCardShown,
} from './RefreshScheduleCard.utils';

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
  const source = getFormattedDataAssetServiceType(data.serviceType ?? '');
  const updatedAt = data.lifeCycle?.updated?.timestamp;
  const lastRefreshed = isRecordedLifeCycleTimestamp(updatedAt)
    ? updatedAt
    : undefined;
  const nextRefresh = getNextRefreshFact(schedules, t, now);
  // Only Power BI records lifeCycle.updated from completed refreshes; other
  // connectors store edit times there.
  const lastRefresh =
    data.dataModelType === DataModelType.PowerBIDataModel
      ? getLastRefreshFact(lastRefreshed, source, t)
      : undefined;

  return (
    <WidgetCard
      dataTestId="refresh-schedule"
      title={t('label.refresh-schedule')}>
      <Box direction="col" gap={4}>
        {schedules.length > 0 ? (
          schedules.map((schedule) => (
            <RefreshScheduleEntry
              key={JSON.stringify(schedule)}
              schedule={schedule}
              source={source}
            />
          ))
        ) : (
          <Box direction="col" gap={1}>
            <Typography size="text-md" weight="semibold">
              {t('label.not-reported')}
            </Typography>
            <Typography color="secondary" size="text-sm">
              {t('message.refresh-schedule-not-reported', { source })}
            </Typography>
          </Box>
        )}
        {nextRefresh && (
          <>
            <Divider />
            <RefreshScheduleFact
              dataTestId="next-refresh"
              label={t('label.next-refresh')}
              {...nextRefresh}
            />
          </>
        )}
        {lastRefresh && (
          <>
            <Divider />
            <RefreshScheduleFact
              dataTestId="last-successful-refresh"
              label={t('label.last-successful-refresh')}
              {...lastRefresh}
            />
          </>
        )}
      </Box>
    </WidgetCard>
  );
};
