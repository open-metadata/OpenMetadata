/*
 *  Copyright 2022 Collate.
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

import { Tooltip } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { pick } from 'lodash';
import { DateRangeObject } from 'Models';
import QueryString from 'qs';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  DEFAULT_RANGE_DATA,
  INITIAL_OPERATION_METRIC_VALUE,
  INITIAL_ROW_METRIC_VALUE,
} from '../../../../../constants/profiler.constant';
import { TableProfile } from '../../../../../generated/entity/data/table';
import useCustomLocation from '../../../../../hooks/useCustomLocation/useCustomLocation';
import { useFqn } from '../../../../../hooks/useFqn';
import {
  getSystemProfileList,
  getTableProfilesList,
} from '../../../../../rest/tableAPI';
import documentationLinksClassBase from '../../../../../utils/DocumentationLinksClassBase';
import { Transi18next } from '../../../../../utils/i18next/LocalUtil';
import {
  calculateCustomMetrics,
  calculateRowCountMetrics,
  calculateSystemMetrics,
} from '../../../../../utils/TableProfilerUtils';
import { isShardedTable } from '../../../../../utils/TableShardingUtils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import PermissionPlaceholder from '../../../../common/EmptyPlaceholder/PermissionPlaceholder';
import SummaryCardV1 from '../../../../common/SummaryCard/SummaryCardV1';
import { ProfileExecutionSource } from '../../../../observability/profiler/ExecutionSource/ProfileExecutionSource';
import CustomBarChart from '../../../../Visualisations/Chart/CustomBarChart';
import { MetricChartType } from '../../ProfilerDashboard/profilerDashboard.interface';
import ProfilerDetailsCard from '../../ProfilerDetailsCard/ProfilerDetailsCard';
import ProfilerStateWrapper from '../../ProfilerStateWrapper/ProfilerStateWrapper.component';
import CustomMetricGraphs from '../CustomMetricGraphs/CustomMetricGraphs.component';
import NoProfilerBanner from '../NoProfilerBanner/NoProfilerBanner.component';
import { TableProfilerChartProps } from '../TableProfiler.interface';
import { useTableProfiler } from '../TableProfilerProvider';

const TableProfilerChart = ({
  entityFqn = '',
  showHeader = true,
  tableDetails,
}: TableProfilerChartProps) => {
  const location = useCustomLocation();
  const {
    isProfilerDataLoading: isSummaryLoading,
    permissions,
    overallSummary,
    isProfilingEnabled,
    customMetric: tableCustomMetric,
    table: contextTable,
  } = useTableProfiler();

  const isSharded = isShardedTable(tableDetails ?? contextTable);
  const { fqn: datasetFQN } = useFqn();

  const dateRangeObject = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    const startTs = searchData.startTs
      ? Number(searchData.startTs)
      : DEFAULT_RANGE_DATA.startTs;
    const endTs = searchData.endTs
      ? Number(searchData.endTs)
      : DEFAULT_RANGE_DATA.endTs;

    return {
      startTs,
      endTs,
      key: searchData.key as string,
      title: searchData.title as string,
    } as DateRangeObject;
  }, [location.search]);

  const { t } = useTranslation();
  const customMetrics = useMemo(
    () => tableDetails?.customMetrics ?? tableCustomMetric?.customMetrics ?? [],
    [tableCustomMetric, tableDetails]
  );

  const [rowCountMetrics, setRowCountMetrics] = useState<MetricChartType>(
    INITIAL_ROW_METRIC_VALUE
  );
  const [operationMetrics, setOperationMetrics] = useState<MetricChartType>(
    INITIAL_OPERATION_METRIC_VALUE
  );
  const [isTableProfilerLoading, setIsTableProfilerLoading] = useState(true);
  const [isSystemProfilerLoading, setIsSystemProfilerLoading] = useState(true);
  const [showSystemMetrics, setShowSystemMetrics] = useState(false);
  const [profileMetrics, setProfileMetrics] = useState<TableProfile[]>([]);
  const profilerDocsLink =
    documentationLinksClassBase.getDocsURLS()
      .DATA_QUALITY_PROFILER_WORKFLOW_DOCS;

  const noProfilerMessage = useMemo(() => {
    return isProfilingEnabled ? (
      t('message.profiler-is-enabled-but-no-data-available')
    ) : (
      // tw:w-auto overrides the trigger's w-max so the sentence wraps in
      // narrow containers such as the custom metric drawer preview.
      <Tooltip title={t('label.documentation')} triggerClassName="tw:w-auto">
        <span>
          <Transi18next
            i18nKey="message.no-profiler-card-message-with-link"
            renderElement={
              <a
                aria-label={t('label.documentation')}
                href={profilerDocsLink}
                rel="noreferrer"
                target="_blank"
              />
            }
          />
        </span>
      </Tooltip>
    );
  }, [isProfilingEnabled]);

  const tableCustomMetricsProfiling = useMemo(
    () => calculateCustomMetrics(profileMetrics, customMetrics),
    [profileMetrics, customMetrics]
  );

  // Changing the date range mid-request must not let a slower, older response
  // overwrite the charts for the current range.
  const latestRequestIdRef = useRef(0);
  const isLatestRequest = (requestId: number) =>
    requestId === latestRequestIdRef.current;

  const fetchTableProfiler = useCallback(
    async (fqn: string, dateRangeObj: DateRangeObject, requestId: number) => {
      setIsTableProfilerLoading(true);
      try {
        const { data } = await getTableProfilesList(fqn, dateRangeObj);
        if (isLatestRequest(requestId)) {
          const rowMetricsData = calculateRowCountMetrics(
            data,
            rowCountMetrics
          );
          setRowCountMetrics(rowMetricsData);
          setProfileMetrics(data);
        }
      } catch (error) {
        if (isLatestRequest(requestId)) {
          showErrorToast(error as AxiosError);
        }
      } finally {
        if (isLatestRequest(requestId)) {
          setIsTableProfilerLoading(false);
        }
      }
    },
    [rowCountMetrics, profileMetrics]
  );
  const fetchSystemProfiler = useCallback(
    async (fqn: string, dateRangeObj: DateRangeObject, requestId: number) => {
      if (isSharded) {
        setShowSystemMetrics(false);
        setIsSystemProfilerLoading(false);

        return;
      }
      setIsSystemProfilerLoading(true);
      try {
        const { data } = await getSystemProfileList(fqn, dateRangeObj);
        if (isLatestRequest(requestId)) {
          setShowSystemMetrics(data.length > 0);
          setOperationMetrics(calculateSystemMetrics(data, operationMetrics));
        }
      } catch (error) {
        if (isLatestRequest(requestId)) {
          setShowSystemMetrics(false);
          showErrorToast(error as AxiosError);
        }
      } finally {
        if (isLatestRequest(requestId)) {
          setIsSystemProfilerLoading(false);
        }
      }
    },
    [operationMetrics, isSharded]
  );

  const fetchProfilerData = useCallback(
    (fqn: string, dateRangeObj: DateRangeObject) => {
      const dateRange = pick(dateRangeObj, ['startTs', 'endTs']);
      const requestId = ++latestRequestIdRef.current;
      fetchTableProfiler(fqn, dateRange, requestId);
      fetchSystemProfiler(fqn, dateRange, requestId);
    },
    [fetchSystemProfiler, fetchTableProfiler]
  );

  useEffect(() => {
    if (datasetFQN || entityFqn) {
      fetchProfilerData(datasetFQN || entityFqn, dateRangeObject);
    } else {
      latestRequestIdRef.current++;
      setIsTableProfilerLoading(false);
      setIsSystemProfilerLoading(false);
    }
  }, [datasetFQN, dateRangeObject, entityFqn]);

  if (permissions && !permissions?.ViewDataProfile) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.data-observability'),
          })}
        />
      </div>
    );
  }

  return (
    <div
      className={classNames('tw:flex tw:flex-col', {
        'tw:gap-[30px]': !isProfilingEnabled,
      })}
      data-testid="table-profiler-chart-container">
      {showHeader && (
        <>
          {!isSummaryLoading && !isProfilingEnabled && <NoProfilerBanner />}

          <div className="tw:grid tw:grid-cols-5 tw:gap-6">
            {overallSummary?.map((summary) => (
              <SummaryCardV1
                extra={summary.extra}
                icon={summary.icon}
                isLoading={isSummaryLoading}
                key={summary.title}
                title={summary.title}
                value={summary.value}
              />
            ))}
          </div>
        </>
      )}
      <div
        className="tw:flex tw:flex-col tw:gap-[30px]"
        data-testid="table-profiler-chart-metrics">
        <ProfileExecutionSource
          isSharded={isSharded}
          profiles={profileMetrics}
        />
        <div data-testid="row-metrics">
          <ProfilerDetailsCard
            chartCollection={rowCountMetrics}
            chartType="area"
            isLoading={isTableProfilerLoading}
            isSharded={isSharded}
            name="rowCount"
            noDataPlaceholderText={noProfilerMessage}
            profiles={profileMetrics}
            title={t('label.data-volume')}
          />
        </div>
        {!isSharded && showSystemMetrics && (
          <ProfilerStateWrapper
            dataTestId="operation-metrics"
            isLoading={isSystemProfilerLoading}
            profilerLatestValueProps={{
              information: operationMetrics.information,
            }}
            title={t('label.volume-change')}>
            <CustomBarChart
              ariaLabel={t('label.volume-change')}
              chartCollection={operationMetrics}
              name="operationMetrics"
              noDataPlaceholderText={noProfilerMessage}
            />
          </ProfilerStateWrapper>
        )}

        <CustomMetricGraphs
          customMetrics={customMetrics}
          customMetricsGraphData={tableCustomMetricsProfiling}
          isLoading={isTableProfilerLoading || isSummaryLoading}
          isSharded={isSharded}
          profiles={profileMetrics}
        />
      </div>
    </div>
  );
};

export default TableProfilerChart;
