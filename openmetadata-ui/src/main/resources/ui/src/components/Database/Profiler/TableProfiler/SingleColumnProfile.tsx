/*
 *  Copyright 2023 Collate.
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
  Box,
  Card,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  chartColor,
  PieChart,
  useChartPalette,
  type PieDatum,
} from '@openmetadata/ui-core-components/charts';
import { AxiosError } from 'axios';
import { first, isString, last, pick } from 'lodash';
import { DateRangeObject } from 'Models';
import QueryString from 'qs';
import { FC, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  DEFAULT_RANGE_DATA,
  INITIAL_COLUMN_METRICS_VALUE,
} from '../../../../constants/profiler.constant';
import { ColumnProfile } from '../../../../generated/entity/data/container';
import { Table } from '../../../../generated/entity/data/table';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { getColumnProfilerList } from '../../../../rest/tableAPI';
import documentationLinksClassBase from '../../../../utils/DocumentationLinksClassBase';
import { Transi18next } from '../../../../utils/i18next/LocalUtil';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import {
  calculateColumnProfilerMetrics,
  calculateCustomMetrics,
  getColumnCustomMetric,
} from '../../../../utils/TableProfilerUtils';
import { ColumnMetricsInterface } from '../../../../utils/TableProfilerUtils.interface';
import { findFieldByFQN } from '../../../../utils/TablePureUtils';
import { isShardedTable } from '../../../../utils/TableShardingUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ProfileExecutionSource } from '../../../observability/profiler/ExecutionSource/ProfileExecutionSource';
import CardinalityDistributionChart from '../../../Visualisations/Chart/CardinalityDistributionChart.component';
import DataDistributionHistogram from '../../../Visualisations/Chart/DataDistributionHistogram.component';
import ProfilerDetailsCard from '../ProfilerDetailsCard/ProfilerDetailsCard';
import ProfilerStateWrapper from '../ProfilerStateWrapper/ProfilerStateWrapper.component';
import ColumnSummary from './ColumnSummary';
import CustomMetricGraphs from './CustomMetricGraphs/CustomMetricGraphs.component';
import { useTableProfiler } from './TableProfilerProvider';

const PIE_SIZE = 160;
const LEGEND_HIDDEN = { show: false };

interface SingleColumnProfileProps {
  activeColumnFqn: string;
  tableDetails?: Table;
}

const SingleColumnProfile: FC<SingleColumnProfileProps> = ({
  activeColumnFqn,
  tableDetails,
}) => {
  const palette = useChartPalette();
  const location = useCustomLocation();
  const {
    isProfilerDataLoading,
    customMetric: tableCustomMetric,
    isProfilingEnabled,
    testCaseSummary,
    table: contextTable,
  } = useTableProfiler();
  const isSharded = isShardedTable(tableDetails ?? contextTable);
  const { t } = useTranslation();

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
  const profilerDocsLink =
    documentationLinksClassBase.getDocsURLS()
      .DATA_QUALITY_PROFILER_WORKFLOW_DOCS;
  const [isLoading, setIsLoading] = useState(true);
  const [columnProfilerData, setColumnProfilerData] = useState<ColumnProfile[]>(
    []
  );
  // Switching column or date range mid-request must not let a slower, older
  // response overwrite the current selection's data.
  const latestRequestIdRef = useRef(0);

  // The page passes only its current page of columns, so fall back to the
  // context table for a column on another page.
  const selectedColumn = useMemo(
    () =>
      findFieldByFQN(tableDetails?.columns ?? [], activeColumnFqn) ??
      findFieldByFQN(contextTable?.columns ?? [], activeColumnFqn),
    [tableDetails, contextTable, activeColumnFqn]
  );

  const customMetrics = useMemo(
    () =>
      getColumnCustomMetric(
        tableDetails?.customMetrics ? tableDetails : tableCustomMetric,
        activeColumnFqn
      ) ?? [],
    [tableCustomMetric, activeColumnFqn, tableDetails]
  );
  const [columnMetric, setColumnMetric] = useState<ColumnMetricsInterface>(
    INITIAL_COLUMN_METRICS_VALUE
  );
  const [isMinMaxStringData, setIsMinMaxStringData] = useState(false);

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
  const columnCustomMetrics = useMemo(
    () => calculateCustomMetrics(columnProfilerData, customMetrics),
    [columnProfilerData, customMetrics]
  );

  const fetchColumnProfilerData = async (
    fqn: string,
    dateRangeObject?: DateRangeObject
  ) => {
    const dateRange = dateRangeObject
      ? pick(dateRangeObject, ['startTs', 'endTs'])
      : DEFAULT_RANGE_DATA;
    const requestId = ++latestRequestIdRef.current;
    const isLatest = () => requestId === latestRequestIdRef.current;
    try {
      setIsLoading(true);
      const { data } = await getColumnProfilerList(fqn, dateRange);
      if (isLatest()) {
        setColumnProfilerData(data);
      }
    } catch (error) {
      if (isLatest()) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatest()) {
        setIsLoading(false);
      }
    }
  };

  const { columnTestData, activeColumnTests } = useMemo(() => {
    const activeColumnTests =
      testCaseSummary?.[activeColumnFqn?.toLocaleLowerCase()];
    const columnTestData: PieDatum[] = [
      {
        name: 'Success',
        value: activeColumnTests?.success ?? 0,
        status: 'success',
      },
      {
        name: 'Failed',
        value: activeColumnTests?.failed ?? 0,
        status: 'failed',
      },
      {
        name: 'Aborted',
        value: activeColumnTests?.aborted ?? 0,
        status: 'warning',
      },
    ];

    return { columnTestData, activeColumnTests };
  }, [testCaseSummary, activeColumnFqn]);

  const { firstDay, currentDay } = useMemo(() => {
    return {
      firstDay: last(columnProfilerData),
      currentDay: first(columnProfilerData),
    };
  }, [columnProfilerData]);

  const createMetricsChartData = () => {
    const profileMetric = calculateColumnProfilerMetrics({
      columnProfilerData,
      ...columnMetric,
    });

    setColumnMetric(profileMetric);

    // only min/max category can be string
    const isMinMaxString =
      isString(columnProfilerData[0]?.min) ||
      isString(columnProfilerData[0]?.max);
    setIsMinMaxStringData(isMinMaxString);
  };

  useEffect(() => {
    createMetricsChartData();
  }, [columnProfilerData]);

  useEffect(() => {
    if (activeColumnFqn) {
      fetchColumnProfilerData(activeColumnFqn, dateRangeObject);
    } else {
      latestRequestIdRef.current++;
      setIsLoading(false);
    }
  }, [activeColumnFqn, dateRangeObject]);

  return (
    <Box
      className="tw:mb-lg"
      data-testid="profiler-tab-container"
      direction="col"
      gap={8}>
      {selectedColumn && (
        // Side by side on the page; wraps to a stack in narrow columns such as
        // the custom metric drawer preview (each card needs at least 20rem).
        <Box gap={5} wrap="wrap">
          <ColumnSummary
            className="tw:min-w-80 tw:grow-14 tw:basis-0"
            column={selectedColumn}
          />
          <Card className="tw:min-w-80 tw:grow-10 tw:basis-0">
            <Card.Header title={t('label.data-quality-test-plural')} />
            <Card.Content>
              <Box align="center" gap={3}>
                <div className="tw:shrink-0" style={{ width: PIE_SIZE }}>
                  <PieChart
                    track
                    ariaLabel={t('label.data-quality-test-plural')}
                    centerLabel={
                      <Box align="center" direction="col">
                        <Typography
                          className="tw:text-primary"
                          data-testid="column-test-total"
                          size="text-sm"
                          weight="semibold">
                          {activeColumnTests?.total ?? 0}
                        </Typography>
                        <Typography
                          color="secondary"
                          size="text-xs"
                          weight="medium">
                          {t('label.total-test-plural')}
                        </Typography>
                      </Box>
                    }
                    data={columnTestData}
                    height={PIE_SIZE}
                    innerRadius="62%"
                    legend={LEGEND_HIDDEN}
                    outerRadius="88%"
                  />
                </div>
                <div className="tw:flex-1 tw:rounded-md tw:bg-secondary tw:p-4">
                  {columnTestData.map((item, index) => (
                    <Box
                      align="center"
                      className="tw:mb-1"
                      justify="between"
                      key={item.name}>
                      <span
                        className="tw:text-sm tw:text-secondary"
                        style={{
                          borderLeft: `4px solid ${chartColor(
                            palette,
                            index,
                            item.status
                          )}`,
                          paddingLeft: '8px',
                          lineHeight: '10px',
                        }}>
                        {item.name}
                      </span>
                      <span className="tw:text-sm tw:font-medium tw:text-primary">
                        {formatNumberWithComma(item.value)}
                      </span>
                    </Box>
                  ))}
                </div>
              </Box>
            </Card.Content>
          </Card>
        </Box>
      )}

      <ProfileExecutionSource
        isSharded={isSharded}
        profiles={columnProfilerData}
      />
      <ProfilerDetailsCard
        chartCollection={columnMetric.countMetrics}
        isLoading={isLoading}
        isSharded={isSharded}
        name="count"
        noDataPlaceholderText={noProfilerMessage}
        profiles={columnProfilerData}
        title={t('label.data-count-plural')}
      />
      <ProfilerDetailsCard
        chartCollection={columnMetric.proportionMetrics}
        isLoading={isLoading}
        isSharded={isSharded}
        name="proportion"
        noDataPlaceholderText={noProfilerMessage}
        profiles={columnProfilerData}
        tickFormatter="%"
        title={t('label.data-proportion-plural')}
      />
      <ProfilerDetailsCard
        chartCollection={columnMetric.mathMetrics}
        isLoading={isLoading}
        isSharded={isSharded}
        name="math"
        noDataPlaceholderText={noProfilerMessage}
        profiles={columnProfilerData}
        showYAxisCategory={isMinMaxStringData}
        // only min/max category can be string
        title={t('label.data-range')}
      />
      <ProfilerDetailsCard
        chartCollection={columnMetric.sumMetrics}
        chartType="area"
        isLoading={isLoading}
        isSharded={isSharded}
        name="sum"
        noDataPlaceholderText={noProfilerMessage}
        profiles={columnProfilerData}
        title={t('label.data-aggregate')}
      />
      <ProfilerDetailsCard
        chartCollection={columnMetric.quartileMetrics}
        isLoading={isLoading}
        isSharded={isSharded}
        name="quartile"
        noDataPlaceholderText={noProfilerMessage}
        profiles={columnProfilerData}
        title={t('label.data-quartile-plural')}
      />
      {firstDay?.histogram || currentDay?.histogram ? (
        <ProfilerStateWrapper
          dataTestId="histogram-metrics"
          isLoading={isLoading}
          title={t('label.data-distribution')}>
          <DataDistributionHistogram
            data={{
              firstDayData: firstDay,
              currentDayData: currentDay,
            }}
            isSharded={isSharded}
            noDataPlaceholderText={noProfilerMessage}
          />
        </ProfilerStateWrapper>
      ) : null}
      {firstDay?.cardinalityDistribution ||
      currentDay?.cardinalityDistribution ? (
        <ProfilerStateWrapper
          dataTestId="cardinality-distribution-metrics"
          isLoading={isLoading}
          title={t('label.cardinality')}>
          <CardinalityDistributionChart
            data={{
              firstDayData: firstDay,
              currentDayData: currentDay,
            }}
            isSharded={isSharded}
            noDataPlaceholderText={noProfilerMessage}
          />
        </ProfilerStateWrapper>
      ) : null}
      <CustomMetricGraphs
        customMetrics={customMetrics}
        customMetricsGraphData={columnCustomMetrics}
        isLoading={isLoading || isProfilerDataLoading}
        isSharded={isSharded}
        profiles={columnProfilerData}
      />
    </Box>
  );
};

export default SingleColumnProfile;
