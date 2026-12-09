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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { PROFILER_FILTER_RANGE } from '../../../constants/profiler.constant';
import {
  OPEN_INCIDENT_STATUS_TYPES,
  RESOLVED_INCIDENT_STATUS_TYPES,
} from '../../../constants/TestSuite.constant';
import { IncidentTimeMetricsType } from '../../../enums/DataQuality.enum';
import {
  getCurrentMillis,
  getEndOfDayInMillis,
  getEpochMillisForPastDays,
  getStartOfDayInMillis,
} from '../../../utils/date-time/DateTimeUtils';
import IncidentTimeChartWidget from '../../DataQuality/ChartWidgets/IncidentTimeChartWidget/IncidentTimeChartWidget.component';
import IncidentTypeAreaChartWidget from '../../DataQuality/ChartWidgets/IncidentTypeAreaChartWidget/IncidentTypeAreaChartWidget.component';
import type { IncidentGroupFilters } from './IncidentGroups/IncidentGroups.types';

const IncidentManagerPageWidgets = ({
  startTs,
  endTs,
}: Pick<IncidentGroupFilters, 'startTs' | 'endTs'>) => {
  const { t } = useTranslation();

  // ADR:2026-12-03-incident-cards-follow-the-list-date-range
  const chartFilter = useMemo(
    () =>
      startTs === undefined && endTs === undefined
        ? {
            startTs: getStartOfDayInMillis(
              getEpochMillisForPastDays(PROFILER_FILTER_RANGE.last60days.days)
            ),
            endTs: getEndOfDayInMillis(getCurrentMillis()),
          }
        : { startTs, endTs },
    [startTs, endTs]
  );

  return (
    <div className="incident-page-widgets tw:rounded-[10px] tw:border tw:border-border-secondary tw:bg-primary tw:p-6 tw:dark:bg-transparent">
      <div className="tw:grid tw:grid-cols-1 tw:gap-6 tw:md:grid-cols-2 tw:xl:grid-cols-4">
        <IncidentTypeAreaChartWidget
          chartFilter={chartFilter}
          description={t('message.open-incident-card-description')}
          height={60}
          incidentStatusTypes={OPEN_INCIDENT_STATUS_TYPES}
          name="open-incident"
          title={t('label.open-incident-plural')}
        />
        <IncidentTypeAreaChartWidget
          chartFilter={chartFilter}
          description={t('message.resolved-incident-card-description')}
          height={60}
          incidentStatusTypes={RESOLVED_INCIDENT_STATUS_TYPES}
          name="resolved-incident"
          title={t('label.resolved-incident-plural')}
        />
        <IncidentTimeChartWidget
          chartFilter={chartFilter}
          description={t('message.response-time-card-description')}
          height={60}
          incidentMetricType={IncidentTimeMetricsType.TIME_TO_RESPONSE}
          name="response-time"
          title={t('label.response-time')}
        />
        <IncidentTimeChartWidget
          chartFilter={chartFilter}
          description={t('message.resolution-time-card-description')}
          height={60}
          incidentMetricType={IncidentTimeMetricsType.TIME_TO_RESOLUTION}
          name="resolution-time"
          title={t('label.resolution-time')}
        />
      </div>
    </div>
  );
};

export default IncidentManagerPageWidgets;
