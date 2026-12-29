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
  Card,
  FeaturedIcon,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import { EntityReferenceType } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { parseInt } from 'lodash';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  INITIAL_DATA_ASSETS_COVERAGE_STATES,
  MAX_LINKED_TEST_SUITES,
} from '../../../../constants/profiler.constant';
import { ExplorePageTabs } from '../../../../enums/Explore.enum';
import { DataQualityPageTabs } from '../../../../pages/DataQuality/DataQualityPage.interface';
import {
  fetchEmptyTableTestSuiteIds,
  fetchEntityCoveredWithDQ,
  fetchStaleTableTestSuiteIds,
  fetchTableCountInTestSuites,
  fetchTableCountWithTests,
  fetchTotalEntityCount,
} from '../../../../rest/dataQualityDashboardAPI';
import {
  getNotCoveredTablesQueryFilter,
  getNotRunTablesQueryFilter,
} from '../../../../utils/DataQuality/DataQualityPureUtils';
import { getPieChartLabel } from '../../../../utils/DataQuality/DataQualityUtils';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { getExplorePath } from '../../../../utils/RouterUtils';
import type { CustomPieChartData } from '../../../Visualisations/Chart/Chart.interface';
import CustomPieChart from '../../../Visualisations/Chart/CustomPieChart.component';
import { PieChartWidgetCommonProps } from '../../DataQuality.interface';

const DataAssetsCoveragePieChartWidget = ({
  className = '',
  chartFilter,
  navigate: navigateProp,
  redirectPath,
}: PieChartWidgetCommonProps) => {
  const { t } = useTranslation();
  const routerNavigate = useNavigate();
  const navigate = navigateProp ?? routerNavigate;
  const {
    data: dataAssetsCoverageStates = INITIAL_DATA_ASSETS_COVERAGE_STATES,
    isLoading,
  } = useQuery({
    queryKey: ['dq-dashboard', 'data-assets-coverage', chartFilter],
    queryFn: async () => {
      // The suite lookups only refine the chart, so a failed one must not take
      // the coverage counts down with it.
      const [emptyTestSuiteIds, staleIds] = await Promise.all([
        fetchEmptyTableTestSuiteIds().catch((): string[] => []),
        fetchStaleTableTestSuiteIds(chartFilter?.startTs).catch(
          (): string[] => []
        ),
      ]);
      const [
        { data: coverageData },
        { data: totalData },
        { data: testedData },
      ] = await Promise.all([
        fetchEntityCoveredWithDQ(chartFilter, false),
        fetchTotalEntityCount(chartFilter),
        fetchTableCountWithTests(chartFilter, emptyTestSuiteIds),
      ]);
      if (coverageData.length === 0 || totalData.length === 0) {
        return INITIAL_DATA_ASSETS_COVERAGE_STATES;
      }

      const covered = parseInt(coverageData[0].originEntityFQN, 10);
      let total = parseInt(totalData[0].fullyQualifiedName, 10);

      if (covered > total) {
        total = covered;
      }

      // A table with tests but no result in the selected dates is "not run".
      // Tables without any test are "not covered", which is exactly what the
      // Explore filter behind that segment lists.
      const withTests = Math.max(
        parseInt(testedData[0]?.fullyQualifiedName ?? '0', 10),
        covered
      );

      const notRun = withTests - covered;

      // Explore can only list the "not run" tables by their test suite. Link
      // there only when those suites account for exactly the counted tables.
      let notRunTestSuiteIds: string[] = [];
      if (
        notRun > 0 &&
        staleIds.length > 0 &&
        staleIds.length <= MAX_LINKED_TEST_SUITES
      ) {
        const staleTables = await fetchTableCountInTestSuites(
          chartFilter,
          staleIds
        )
          .then(({ data }) => parseInt(data[0]?.fullyQualifiedName ?? '0', 10))
          .catch(() => 0);
        notRunTestSuiteIds = staleTables === notRun ? staleIds : [];
      }

      return {
        covered,
        notRun,
        notRunTestSuiteIds,
        notCovered: Math.max(total - withTests, 0),
        total,
        emptyTestSuiteIds,
      };
    },
  });

  const handleSegmentClick = useCallback(
    (_entry: CustomPieChartData, index: number) => {
      const { emptyTestSuiteIds, notRunTestSuiteIds } =
        dataAssetsCoverageStates;
      let quickFilter;
      if (index === 1 && notRunTestSuiteIds.length > 0) {
        quickFilter = getNotRunTablesQueryFilter(
          notRunTestSuiteIds,
          chartFilter
        );
      } else if (index === 2) {
        quickFilter = getNotCoveredTablesQueryFilter(
          chartFilter,
          emptyTestSuiteIds.slice(0, MAX_LINKED_TEST_SUITES)
        );
      }

      if (quickFilter) {
        navigate(
          getExplorePath({
            tab: ExplorePageTabs.TABLES,
            extraParameters: { quickFilter: JSON.stringify(quickFilter) },
            isPersistFilters: false,
          })
        );
      } else {
        navigate(
          redirectPath ??
            observabilityRouterClassBase.getDataQualityPagePath(
              DataQualityPageTabs.TEST_SUITES
            )
        );
      }
    },
    [chartFilter, dataAssetsCoverageStates, navigate, redirectPath]
  );

  const { data, chartLabel } = useMemo(
    () => ({
      data: [
        {
          name: t('label.covered'),
          value: dataAssetsCoverageStates.covered,
          status: 'success' as const,
        },
        {
          name: t('label.not-run'),
          value: dataAssetsCoverageStates.notRun,
          status: 'warning' as const,
        },
        {
          name: t('label.not-covered'),
          value: dataAssetsCoverageStates.notCovered,
          status: 'failed' as const,
        },
      ],
      chartLabel: getPieChartLabel(
        t('label.table-plural'),
        dataAssetsCoverageStates.total
      ),
    }),
    [dataAssetsCoverageStates]
  );

  if (isLoading) {
    return (
      <Card
        className={className}
        data-testid="data-assets-coverage-pie-chart-widget">
        <Card.Content>
          <Skeleton height={200} width="100%" />
        </Card.Content>
      </Card>
    );
  }

  return (
    <Card
      className={className}
      data-testid="data-assets-coverage-pie-chart-widget">
      <Card.Content>
        <div className="d-flex flex-column items-center">
          <div className="d-flex items-center gap-2">
            <FeaturedIcon
              color="brand"
              icon={EntityReferenceType}
              size="sm"
              theme="light"
            />
            <Typography as="span" className="font-semibold text-sm">
              {t('label.data-asset-plural-coverage')}
            </Typography>
          </div>
          <CustomPieChart
            showLegends
            ariaLabel={t('label.data-asset-plural-coverage')}
            data={data}
            label={chartLabel}
            name="data-assets-coverage"
            onSegmentClick={handleSegmentClick}
          />
        </div>
      </Card.Content>
    </Card>
  );
};

export default DataAssetsCoveragePieChartWidget;
