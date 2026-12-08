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

import type { ChartStatus } from '@openmetadata/ui-core-components/charts';
import { TestCaseStatus } from '../../../generated/entity/feed/testCaseResult';
import type { CustomAreaChartData } from '../../Visualisations/Chart/Chart.interface';

/** Stable fallback while an area chart has no data, so its memoized body doesn't recompute. */
export const EMPTY_CHART_DATA: CustomAreaChartData[] = [];

/** Segment order for TestCaseStatusPieChartWidget: Success, Failed, Aborted */
export const TEST_CASE_STATUS_PIE_SEGMENT_ORDER: TestCaseStatus[] = [
  TestCaseStatus.Success,
  TestCaseStatus.Failed,
  TestCaseStatus.Aborted,
];

/**
 * Shared segment order for binary-status pie charts (Success, Failed).
 * Used by EntityHealthStatusPieChartWidget (Healthy → Success, Unhealthy → Failed)
 * and DataAssetsCoveragePieChartWidget (Covered → Success, Not covered → Failed).
 */
export const BINARY_STATUS_PIE_SEGMENT_ORDER: TestCaseStatus[][] = [
  [TestCaseStatus.Success, TestCaseStatus.Queued],
  [TestCaseStatus.Failed, TestCaseStatus.Aborted],
];

/** Chart colour of a test case status, for the status area charts. */
export const TEST_CASE_STATUS_CHART_STATUS: Partial<
  Record<TestCaseStatus, ChartStatus>
> = {
  [TestCaseStatus.Success]: 'success',
  [TestCaseStatus.Failed]: 'failed',
  [TestCaseStatus.Aborted]: 'warning',
};

/** Ringed status-icon look shared by the DQ statistic and status-chart widgets. */
export const STATUS_ICON_CLASS =
  'tw:size-10 tw:shrink-0 tw:rounded-full tw:border-6 tw:p-1.5 tw:*:size-5';

export const STATUS_ICON_COLOR_CLASS: Record<string, string> = {
  success:
    'tw:border-utility-success-50 tw:bg-utility-success-100 tw:text-utility-success-700',
  failed:
    'tw:border-utility-error-50 tw:bg-utility-error-100 tw:text-utility-error-700',
  aborted:
    'tw:border-utility-warning-50 tw:bg-utility-warning-100 tw:text-utility-warning-600',
};
