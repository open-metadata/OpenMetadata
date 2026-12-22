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

import { DataInsightIndex, SystemChartType } from '../enums/DataInsight.enum';
import { ReportData } from '../generated/analytics/reportData';
import { DataReportIndex } from '../generated/dataInsight/dataInsightChart';
import { DataInsightChartType } from '../generated/dataInsight/dataInsightChartResult';
import { KpiResult, KpiTargetType } from '../generated/dataInsight/kpi/kpi';
import type { KeysOfUnion } from './search.interface';

export interface ChartAggregateParam {
  dataInsightChartName: DataInsightChartType;
  dataReportIndex: DataReportIndex;
  startTs?: number;
  endTs?: number;
  from?: number;
  size?: number;
  queryFilter?: string;
  tier?: string[];
  team?: string[];
}

export interface ChartFilter {
  team?: string[];
  tier?: string[];
  startTs: number;
  endTs: number;
}

/** Formats one tooltip value; `key` is the series it belongs to. */
export type DataInsightValueFormatter = (
  value: number | string,
  key?: string
) => string | number;

export interface UIKpiResult extends KpiResult {
  target: number;
  metricType: KpiTargetType;
  startDate: number;
  endDate: number;
  displayName: string;
}

export enum DataInsightTabs {
  DATA_ASSETS = 'data-assets',
  APP_ANALYTICS = 'app-analytics',
  KPIS = 'kpi',
  COST_ANALYSIS = 'cost-analysis',
}

export enum KpiDate {
  START_DATE = 'startDate',
  END_DATE = 'endDate',
}

export type ChartValue = string | number | undefined;

export type AggregatedCostAnalysisReportDataSearchSource = ReportData; // extends EntityInterface

export type DataInsightSearchRequest = {
  pageNumber?: number;
  pageSize?: number;
  searchIndex?: DataInsightIndex.AGGREGATED_COST_ANALYSIS_REPORT_DATA;
  query?: string;
  queryFilter?: Record<string, unknown>;
  postFilter?: Record<string, unknown>;
  sortField?: string;
  sortOrder?: string;
  includeDeleted?: boolean;
  trackTotalHits?: boolean;
  filters?: string;
} & (
  | {
      fetchSource: true;
      includeFields?: KeysOfUnion<AggregatedCostAnalysisReportDataSearchSource>[];
    }
  | {
      fetchSource?: false;
    }
);

export type entitySummeryList = {
  label: string;
  labelData?: Record<string, string | number | boolean>;
  latest: number;
  type: SystemChartType;
  id: SystemChartType;
};

export interface DataInsightCustomChartResult {
  results: Array<{
    count: number;
    day: number;
    group: string;
    term: string;
    metric?: string;
  }>;
}

export interface ChartData {
  day: number;
  count: number;
}

export interface ChartSeriesData {
  chartType?: SystemChartType;
  percentageChange?: number;
  currentPercentage: number;
  isIncreased?: boolean;
  noRecords?: boolean;
  numberOfDays: number;
}

export interface ChartsResults {
  platformInsightsChart: ChartSeriesData[];
  piiDistributionChart: ChartData[];
  tierDistributionChart: ChartData[];
}
