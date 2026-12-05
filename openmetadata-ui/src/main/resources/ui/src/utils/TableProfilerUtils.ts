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

import { isUndefined, last, sortBy } from 'lodash';
import { MetricChartType } from '../components/Database/Profiler/ProfilerDashboard/profilerDashboard.interface';
import { NO_DATA_PLACEHOLDER } from '../constants/constants';
import { SystemProfile } from '../generated/api/data/createTableProfile';
import {
  ColumnProfile,
  Table,
  TableProfile,
} from '../generated/entity/data/table';
import { CustomMetric } from '../generated/tests/customMetric';
import {
  customFormatDateTime,
  DATE_TIME_12_HOUR_FORMAT,
} from './date-time/DateTimeUtils';
import { calculatePercentage, formatNumberWithComma } from './NumberUtils';
import { isHasKey } from './ObjectUtils';
import {
  CalculateColumnProfilerMetricsInterface,
  ColumnMetricsInterface,
} from './TableProfilerUtils.interface';

export const calculateRowCountMetrics = (
  profiler: TableProfile[],
  currentMetrics: MetricChartType
): MetricChartType => {
  const rowCountMetricData: MetricChartType['data'] = [];

  // reverse the profiler data to show the latest data at the top
  for (let i = profiler.length - 1; i >= 0; i--) {
    const data = profiler[i];
    const timestamp = customFormatDateTime(
      data.timestamp,
      DATE_TIME_12_HOUR_FORMAT
    );

    rowCountMetricData.push({
      name: timestamp,
      timestamp: data.timestamp,
      rowCount: data.rowCount,
    });
  }

  const countMetricInfo = currentMetrics.information.map((item) => ({
    ...item,
    latestValue:
      rowCountMetricData[rowCountMetricData.length - 1]?.[item.dataKey],
  }));

  return { data: rowCountMetricData, information: countMetricInfo };
};

export const calculateSystemMetrics = (
  profiler: SystemProfile[],
  currentMetrics: MetricChartType,
  stackId?: string
) => {
  const operationMetrics: MetricChartType['data'] = [];
  const latestOperations = new Map<string, SystemProfile>();

  // reverse the profiler data to show the latest data at the top
  for (let i = profiler.length - 1; i >= 0; i--) {
    const data = profiler[i];
    const timestamp = customFormatDateTime(
      data.timestamp,
      DATE_TIME_12_HOUR_FORMAT
    );

    // Store latest operation if not already stored
    if (data.operation) {
      latestOperations.set(data.operation, data);
    }

    operationMetrics.push({
      name: timestamp,
      timestamp: Number(data.timestamp),
      [data.operation ?? 'value']: data.rowsAffected,
    });
  }

  const operationMetricsInfo = currentMetrics.information.map((item) => ({
    ...item,
    stackId,
    latestValue: latestOperations.get(item.dataKey)?.rowsAffected,
    extra: latestOperations.get(item.dataKey)?.timestamp
      ? customFormatDateTime(
          latestOperations.get(item.dataKey)?.timestamp,
          DATE_TIME_12_HOUR_FORMAT
        )
      : '--',
  }));

  return {
    data: operationMetrics,
    information: operationMetricsInfo,
  };
};

// organize custom metrics data based on timestamp
export const calculateCustomMetrics = (
  profiler: TableProfile[],
  customMetrics: CustomMetric[]
) => {
  const updateProfilerData = sortBy(profiler, 'timestamp');
  const customMetricsData: Record<string, MetricChartType['data']> =
    customMetrics.reduce((acc, metric) => {
      acc[metric.name] = [];

      return acc;
    }, {} as Record<string, MetricChartType['data']>);

  updateProfilerData.forEach((data) => {
    const timestamp = customFormatDateTime(
      data.timestamp,
      DATE_TIME_12_HOUR_FORMAT
    );
    data?.customMetrics?.forEach((metric) => {
      if (!isUndefined(metric.name)) {
        const updatedMetric = {
          [metric.name]: metric.value,
          formattedTimestamp: timestamp,
          timestamp: data.timestamp,
        };
        if (isUndefined(customMetricsData?.[metric.name])) {
          customMetricsData[metric.name] = [updatedMetric];
        } else {
          customMetricsData[metric.name].push(updatedMetric);
        }
      }
    });
  });

  return customMetricsData;
};

export const getColumnCustomMetric = (table?: Table, columnFqn?: string) => {
  return table?.columns.find(
    (column) => column.fullyQualifiedName === columnFqn
  )?.customMetrics;
};

export const calculateColumnProfilerMetrics = ({
  columnProfilerData,
  countMetrics,
  proportionMetrics,
  mathMetrics,
  sumMetrics,
  quartileMetrics,
}: CalculateColumnProfilerMetricsInterface): ColumnMetricsInterface => {
  const updateProfilerData = sortBy(columnProfilerData, 'timestamp');
  const countMetricData: MetricChartType['data'] = [];
  const proportionMetricData: MetricChartType['data'] = [];
  const mathMetricData: MetricChartType['data'] = [];
  const sumMetricData: MetricChartType['data'] = [];
  const quartileMetricData: MetricChartType['data'] = [];
  updateProfilerData.forEach((col) => {
    const { timestamp, sum } = col;
    const name = customFormatDateTime(timestamp, DATE_TIME_12_HOUR_FORMAT);
    const defaultData = { name, timestamp };

    if (
      isHasKey(col, [
        'distinctCount',
        'nullCount',
        'uniqueCount',
        'valuesCount',
      ])
    ) {
      const { distinctCount, nullCount, uniqueCount, valuesCount } = col;
      countMetricData.push({
        ...defaultData,
        distinctCount,
        nullCount,
        uniqueCount,
        valuesCount,
      });
    }

    if (isHasKey(col, ['sum'])) {
      sumMetricData.push({
        ...defaultData,
        sum,
      });
    }

    if (isHasKey(col, ['max', 'min', 'mean'])) {
      const { max, min, mean } = col;
      mathMetricData.push({
        ...defaultData,
        max,
        min,
        mean,
      });
    }

    if (
      isHasKey(col, [
        'distinctProportion',
        'nullProportion',
        'uniqueProportion',
      ])
    ) {
      const { distinctProportion, nullProportion, uniqueProportion } = col;
      proportionMetricData.push({
        ...defaultData,
        distinctProportion: isUndefined(distinctProportion)
          ? undefined
          : Math.round(distinctProportion * 100),
        nullProportion: isUndefined(nullProportion)
          ? undefined
          : Math.round(nullProportion * 100),
        uniqueProportion: isUndefined(uniqueProportion)
          ? undefined
          : Math.round(uniqueProportion * 100),
      });
    }

    if (
      isHasKey(col, [
        'firstQuartile',
        'thirdQuartile',
        'interQuartileRange',
        'median',
      ])
    ) {
      const { firstQuartile, thirdQuartile, interQuartileRange, median } = col;
      quartileMetricData.push({
        ...defaultData,
        firstQuartile,
        thirdQuartile,
        interQuartileRange,
        median,
      });
    }
  });

  const countMetricInfo = countMetrics.information.map((item) => ({
    ...item,
    latestValue: last(countMetricData)?.[item.dataKey],
  }));
  const proportionMetricInfo = proportionMetrics.information.map((item) => ({
    ...item,
    latestValue: isUndefined(last(proportionMetricData)?.[item.dataKey])
      ? undefined
      : Number.parseFloat(
          `${last(proportionMetricData)?.[item.dataKey]}`
        ).toFixed(2),
  }));
  const mathMetricInfo = mathMetrics.information.map((item) => ({
    ...item,
    latestValue: last(mathMetricData)?.[item.dataKey],
  }));
  const sumMetricInfo = sumMetrics.information.map((item) => ({
    ...item,
    latestValue: last(sumMetricData)?.[item.dataKey],
  }));
  const quartileMetricInfo = quartileMetrics.information.map((item) => ({
    ...item,
    latestValue: last(quartileMetricData)?.[item.dataKey],
  }));

  return {
    countMetrics: {
      information: countMetricInfo,
      data: countMetricData,
    },
    proportionMetrics: {
      information: proportionMetricInfo,
      data: proportionMetricData,
    },
    mathMetrics: {
      information: mathMetricInfo,
      data: mathMetricData,
    },
    sumMetrics: {
      information: sumMetricInfo,
      data: sumMetricData,
    },
    quartileMetrics: {
      information: quartileMetricInfo,
      data: quartileMetricData,
    },
  };
};

export interface KeyProfileMetricConfig {
  key: keyof ColumnProfile;
  labelKey: string;
  tooltipKey?: string;
  formatter?: (value: number) => string | number;
}

export const KEY_PROFILE_METRIC_CONFIGS: KeyProfileMetricConfig[] = [
  {
    key: 'uniqueProportion',
    labelKey: 'label.uniqueness',
    tooltipKey: 'message.uniqueness-profile-metric-description',
    formatter: (value) => calculatePercentage(value, 1, 0, true),
  },
  {
    key: 'nullProportion',
    labelKey: 'label.nullness',
    tooltipKey: 'message.nullness-profile-metric-description',
    formatter: (value) => calculatePercentage(value, 1, 0, true),
  },
  {
    key: 'distinctProportion',
    labelKey: 'label.distinct',
    tooltipKey: 'message.distinct-profile-metric-description',
    formatter: (value) => calculatePercentage(value, 1, 0, true),
  },
  {
    key: 'valuesCount',
    labelKey: 'label.value-count',
    tooltipKey: 'message.value-count-profile-metric-description',
    formatter: (value) => formatNumberWithComma(value),
  },
];

export const formatProfileMetricValue = (
  value: number | null | undefined,
  formatter?: (value: number) => string | number
): string | number => {
  if (value === null || value === undefined) {
    return NO_DATA_PLACEHOLDER;
  }

  return formatter ? formatter(value) : value;
};

export const getKeyProfileMetrics = (
  profile: ColumnProfile | undefined,
  t: (key: string) => string
) => {
  return KEY_PROFILE_METRIC_CONFIGS.map((config) => ({
    label: t(config.labelKey),
    value: profile
      ? formatProfileMetricValue(
          profile[config.key] as number | null | undefined,
          config.formatter
        )
      : NO_DATA_PLACEHOLDER,
    tooltip: config.tooltipKey ? t(config.tooltipKey) : undefined,
  }));
};
