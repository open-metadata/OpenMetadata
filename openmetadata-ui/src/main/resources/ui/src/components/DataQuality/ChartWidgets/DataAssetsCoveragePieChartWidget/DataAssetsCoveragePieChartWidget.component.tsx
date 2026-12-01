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
import { Card, Skeleton, Typography } from '@openmetadata/ui-core-components';
import { EntityReferenceType } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { parseInt } from 'lodash';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { INITIAL_DATA_ASSETS_COVERAGE_STATES } from '../../../../constants/profiler.constant';
import { ExplorePageTabs } from '../../../../enums/Explore.enum';
import { DataQualityPageTabs } from '../../../../pages/DataQuality/DataQualityPage.interface';
import {
  fetchEntityCoveredWithDQ,
  fetchTotalEntityCount,
} from '../../../../rest/dataQualityDashboardAPI';
import { getNotCoveredTablesQueryFilter } from '../../../../utils/DataQuality/DataQualityPureUtils';
import { getPieChartLabel } from '../../../../utils/DataQuality/DataQualityUtils';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { getExplorePath } from '../../../../utils/RouterUtils';
import type { CustomPieChartData } from '../../../Visualisations/Chart/Chart.interface';
import CustomPieChart from '../../../Visualisations/Chart/CustomPieChart.component';
import { PieChartWidgetCommonProps } from '../../DataQuality.interface';
import '../chart-widgets.less';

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
      const [{ data: coverageData }, { data: totalData }] = await Promise.all([
        fetchEntityCoveredWithDQ(chartFilter, false),
        fetchTotalEntityCount(chartFilter),
      ]);
      if (coverageData.length === 0 || totalData.length === 0) {
        return INITIAL_DATA_ASSETS_COVERAGE_STATES;
      }

      const covered = parseInt(coverageData[0].originEntityFQN, 10);
      let total = parseInt(totalData[0].fullyQualifiedName, 10);

      if (covered > total) {
        total = covered;
      }

      return { covered, notCovered: total - covered, total };
    },
  });

  const handleSegmentClick = useCallback(
    (_entry: CustomPieChartData, index: number) => {
      if (index === 0) {
        const testSuitesPath =
          observabilityRouterClassBase.getDataQualityPagePath(
            DataQualityPageTabs.TEST_SUITES
          );
        navigate(redirectPath ?? testSuitesPath);
      } else if (index === 1) {
        navigate(
          getExplorePath({
            tab: ExplorePageTabs.TABLES,
            extraParameters: {
              page: '1',
              quickFilter: JSON.stringify(
                getNotCoveredTablesQueryFilter(chartFilter)
              ),
            },
            isPersistFilters: false,
          })
        );
      }
    },
    [chartFilter, navigate, redirectPath]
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
            <div className="custom-chart-icon-background data-assets-coverage-icon icon-container">
              <EntityReferenceType />
            </div>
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
