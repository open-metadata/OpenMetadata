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
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { parseInt } from 'lodash';
import {
  INITIAL_DATA_ASSETS_COVERAGE_STATES,
  MAX_LINKED_TEST_SUITES,
} from '../../../../constants/profiler.constant';
import { DataQualityDashboardChartFilters } from '../../../../interface/observability/dataQuality.interface';
import {
  fetchEmptyTableTestSuiteIds,
  fetchEntityCoveredWithDQ,
  fetchStaleTableTestSuiteIds,
  fetchTableCountInTestSuites,
  fetchTableCountWithTestSuite,
  fetchTotalEntityCount,
} from '../../../../rest/dataQualityDashboardAPI';
import {
  getCoveredTablesQueryFilter,
  getNotCoveredTablesQueryFilter,
  getNotRunTablesQueryFilter,
} from '../../../../utils/DataQuality/DataQualityPureUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';

type DataAssetsCoverage = typeof INITIAL_DATA_ASSETS_COVERAGE_STATES;

// The suite lookups only refine the chart, so a failed one must not take the
// coverage counts down with it. It is still reported, because the counts can be
// off without it, and resolves to null so that it is not mistaken for "none".
const reportLookupError = (error: AxiosError) => {
  showErrorToast(error);

  return null;
};

const parseCount = (value?: string) => parseInt(value ?? '0', 10);

const countTablesInSuites = async (
  testSuiteIds: string[],
  chartFilter?: DataQualityDashboardChartFilters
): Promise<number | null> => {
  if (testSuiteIds.length === 0) {
    return 0;
  }

  return fetchTableCountInTestSuites(chartFilter, testSuiteIds)
    .then(({ data }) => parseCount(data[0]?.fullyQualifiedName))
    .catch(reportLookupError);
};

// Table suites left with no tests, and how many of the filtered tables have one.
// Null when either could not be fetched.
const findEmptySuites = async (
  chartFilter?: DataQualityDashboardChartFilters
) => {
  const ids = await fetchEmptyTableTestSuiteIds().catch(reportLookupError);
  const tables = ids ? await countTablesInSuites(ids, chartFilter) : null;

  return ids && tables !== null ? { ids, tables } : null;
};

// Explore can only list the "not run" tables by their test suite. Returns the
// suites only when they account for exactly the counted tables.
const findNotRunSuiteIds = async (
  staleIds: string[],
  notRun: number,
  chartFilter?: DataQualityDashboardChartFilters
): Promise<string[]> => {
  const canLink = notRun > 0 && staleIds.length <= MAX_LINKED_TEST_SUITES;
  const staleTables = canLink
    ? await countTablesInSuites(staleIds, chartFilter)
    : 0;

  return canLink && staleTables === notRun ? staleIds : [];
};

// Explore lists the covered tables as "has tests" minus the not run ones, which
// only holds when both sides are known exactly and fit in the link.
const findCoveredExclusions = ({
  covered,
  testedTables,
  notRun,
  notRunTestSuiteIds,
  emptyTestSuiteIds,
}: {
  covered: number;
  testedTables: number;
  notRun: number;
  notRunTestSuiteIds: string[];
  emptyTestSuiteIds: string[];
}) => {
  const isExact =
    covered > 0 &&
    testedTables >= covered &&
    (notRun === 0 || notRunTestSuiteIds.length > 0);
  const linkedIds = emptyTestSuiteIds.length + notRunTestSuiteIds.length;

  return isExact && linkedIds <= MAX_LINKED_TEST_SUITES
    ? notRunTestSuiteIds
    : null;
};

const fetchDataAssetsCoverage = async (
  chartFilter?: DataQualityDashboardChartFilters
): Promise<DataAssetsCoverage> => {
  // The counts are requested in the same tick as the other dashboard widgets',
  // so they share one batch request. They must not wait for the suite lookups.
  const [
    emptySuites,
    staleIds,
    [{ data: coverageData }, { data: totalData }, { data: suiteData }],
  ] = await Promise.all([
    findEmptySuites(chartFilter),
    fetchStaleTableTestSuiteIds(chartFilter?.startTs).catch(reportLookupError),
    Promise.all([
      fetchEntityCoveredWithDQ(chartFilter, false),
      fetchTotalEntityCount(chartFilter),
      fetchTableCountWithTestSuite(chartFilter),
    ]),
  ]);
  if (coverageData.length === 0 || totalData.length === 0) {
    return INITIAL_DATA_ASSETS_COVERAGE_STATES;
  }

  const covered = parseInt(coverageData[0].originEntityFQN, 10);
  const total = Math.max(
    parseInt(totalData[0].fullyQualifiedName, 10),
    covered
  );
  // A table with tests but no result in the selected dates is "not run". Tables
  // without any test are "not covered", including those left with an empty
  // suite after their tests were deleted.
  const testedTables =
    parseCount(suiteData[0]?.fullyQualifiedName) - (emptySuites?.tables ?? 0);
  const withTests = Math.max(testedTables, covered);
  const notRun = withTests - covered;
  // Without the empty suites the counts may be off, so nothing is listed.
  const emptyTestSuiteIds = emptySuites?.ids ?? null;
  const notRunTestSuiteIds = emptyTestSuiteIds
    ? await findNotRunSuiteIds(staleIds ?? [], notRun, chartFilter)
    : [];

  return {
    covered,
    notRun,
    notCovered: Math.max(total - withTests, 0),
    total,
    emptyTestSuiteIds,
    notRunTestSuiteIds,
    coveredExcludedSuiteIds:
      emptyTestSuiteIds &&
      findCoveredExclusions({
        covered,
        testedTables,
        notRun,
        notRunTestSuiteIds,
        emptyTestSuiteIds,
      }),
  };
};

/**
 * The Explore filter listing exactly the tables of a segment (0 Covered, 1 Not
 * Run, 2 Not Covered), or undefined when Explore cannot list them.
 */
export const getCoverageSegmentFilter = (
  index: number,
  {
    coveredExcludedSuiteIds,
    emptyTestSuiteIds,
    notRunTestSuiteIds,
  }: DataAssetsCoverage,
  chartFilter?: DataQualityDashboardChartFilters
) => {
  if (!emptyTestSuiteIds) {
    return undefined;
  }
  if (index === 0) {
    return coveredExcludedSuiteIds
      ? getCoveredTablesQueryFilter(
          coveredExcludedSuiteIds,
          emptyTestSuiteIds,
          chartFilter
        )
      : undefined;
  }
  if (index === 1) {
    return notRunTestSuiteIds.length > 0
      ? getNotRunTablesQueryFilter(notRunTestSuiteIds, chartFilter)
      : undefined;
  }

  return emptyTestSuiteIds.length <= MAX_LINKED_TEST_SUITES
    ? getNotCoveredTablesQueryFilter(chartFilter, emptyTestSuiteIds)
    : undefined;
};

export const useDataAssetsCoverage = (
  chartFilter?: DataQualityDashboardChartFilters
) =>
  useQuery({
    queryKey: ['dq-dashboard', 'data-assets-coverage', chartFilter],
    queryFn: () => fetchDataAssetsCoverage(chartFilter),
  });
