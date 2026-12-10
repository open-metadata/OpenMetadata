/*
 *  Copyright 2024 Collate.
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
  Skeleton,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { Alert, Check } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import classNames from 'classnames';
import { last, toLower } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { TestCaseStatus } from '../../../../generated/entity/feed/testCaseResult';
import { fetchTestCaseStatusMetricsByDays } from '../../../../rest/dataQualityDashboardAPI';
import CustomAreaChart from '../../../Visualisations/Chart/CustomAreaChart.component';
import { TestCaseStatusAreaChartWidgetProps } from '../../DataQuality.interface';
import {
  EMPTY_CHART_DATA,
  STATUS_ICON_CLASS,
  STATUS_ICON_COLOR_CLASS,
  TEST_CASE_STATUS_CHART_STATUS,
} from '../ChartWidgets.constants';

const TestCaseStatusAreaChartWidget = ({
  testCaseStatus,
  name,
  title,
  chartFilter,
  height,
  redirectPath,
  showIcon = false,
  className,
  footerWhenEmpty,
}: TestCaseStatusAreaChartWidgetProps) => {
  const { t } = useTranslation();
  const { data: chartData = EMPTY_CHART_DATA, isLoading: isChartLoading } =
    useQuery({
      queryKey: [
        'dq-dashboard',
        'test-case-status-metrics',
        testCaseStatus,
        chartFilter,
      ],
      queryFn: async () => {
        const { data } = await fetchTestCaseStatusMetricsByDays(
          testCaseStatus,
          chartFilter
        );
        const updatedData = data.map((cur) => {
          return {
            timestamp: +cur.timestamp,
            count: +cur['testCase.fullyQualifiedName'],
          };
        });
        // Aggregation buckets are not guaranteed to arrive chronologically;
        // Recharts expects an ascending x-axis for a stable trend line.
        updatedData.sort((first, second) => first.timestamp - second.timestamp);

        return updatedData;
      },
    });

  const bodyElement = useMemo(() => {
    const latestValue = last(chartData)?.count ?? 0;
    let Icon = Check;

    if (testCaseStatus === TestCaseStatus.Failed) {
      Icon = Alert;
    }

    const showEmptyFooter =
      !isChartLoading && latestValue === 0 && Boolean(footerWhenEmpty);

    return (
      <>
        <div className="tw:flex tw:items-center tw:gap-4">
          {showIcon && (
            <div
              className={classNames(
                'test-case-status-icon tw:flex tw:items-center tw:justify-center',
                toLower(testCaseStatus),
                STATUS_ICON_CLASS,
                STATUS_ICON_COLOR_CLASS[toLower(testCaseStatus)] ??
                  'tw:border-utility-gray-50 tw:bg-utility-gray-100 tw:text-utility-gray-900'
              )}>
              <Icon />
            </div>
          )}
          <div className="chart-widget-header">
            <Typography
              as="p"
              className={classNames(
                'chart-widget-title tw:font-semibold tw:text-sm',
                {
                  'tw:mb-0': showIcon,
                }
              )}>
              {title}
            </Typography>
            <Typography
              as="p"
              className="tw:group-hover:underline"
              data-testid="total-value"
              size="text-xl"
              weight="semibold">
              {latestValue}
            </Typography>
          </div>
        </div>

        {showEmptyFooter ? (
          <Tooltip title={t('label.no-data')} triggerClassName="tw:w-full">
            <div className="tw:flex tw:items-center tw:*:h-auto tw:*:max-h-8 tw:*:w-full">
              {footerWhenEmpty}
            </div>
          </Tooltip>
        ) : (
          <CustomAreaChart
            ariaLabel={title}
            data={chartData}
            height={height}
            name={name}
            status={TEST_CASE_STATUS_CHART_STATUS[testCaseStatus]}
          />
        )}
      </>
    );
  }, [
    title,
    chartData,
    name,
    height,
    footerWhenEmpty,
    isChartLoading,
    t,
    testCaseStatus,
    showIcon,
  ]);

  const containerClassName = classNames(
    'test-case-area-chart-widget-container tw:relative tw:bg-secondary_subtle tw:p-4',
    className
  );

  if (isChartLoading) {
    return <Skeleton height={120} width="100%" />;
  }

  return (
    <div
      className={containerClassName}
      data-testid={`test-case-${testCaseStatus}-area-chart-widget`}>
      <div className="chart-widget-content">
        {redirectPath ? (
          <Link className="no-underline tw:group" to={redirectPath}>
            {bodyElement}
          </Link>
        ) : (
          bodyElement
        )}
      </div>
    </div>
  );
};

export default TestCaseStatusAreaChartWidget;
