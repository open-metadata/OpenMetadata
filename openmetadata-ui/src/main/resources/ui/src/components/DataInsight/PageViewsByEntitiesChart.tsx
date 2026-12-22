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

import {
  Card,
  Grid,
  SkeletonParagraph,
} from '@openmetadata/ui-core-components';
import {
  LineChart,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';

import { AxiosError } from 'axios';
import { FC, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  DI_STRUCTURE,
  GRAPH_HEIGHT,
} from '../../constants/DataInsight.constants';
import { DataReportIndex } from '../../generated/dataInsight/dataInsightChart';
import { DataInsightChartType } from '../../generated/dataInsight/dataInsightChartResult';
import { PageViewsByEntities } from '../../generated/dataInsight/type/pageViewsByEntities';
import { useLatestRequest } from '../../hooks/common/useLatestRequest';
import { ChartFilter } from '../../interface/data-insight.interface';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import { getLayoutGutter } from '../../utils/common/layout.utils';
import {
  getDataInsightLineSeries,
  getDataInsightTooltip,
  HIDDEN_CHART_LEGEND,
} from '../../utils/DataInsightChartUtils';
import {
  getGraphDataByEntityType,
  isChartRefusedError,
  sortEntityByValue,
} from '../../utils/DataInsightPureUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import PageHeader from '../PageHeader/PageHeader.component';
import { ChartEmptyState } from './ChartEmptyState/ChartEmptyState';
import './data-insight-detail.less';
import TotalEntityInsightSummary from './TotalEntityInsightSummary.component';
type PageViewsRow = Record<string, number | string>;

interface Props {
  chartFilter: ChartFilter;
  selectedDays: number;
}

const PageViewsByEntitiesChart: FC<Props> = ({ chartFilter, selectedDays }) => {
  const [pageViewsByEntities, setPageViewsByEntities] =
    useState<PageViewsByEntities[]>();

  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [isRefused, setIsRefused] = useState<boolean>(false);
  const [activeKeys, setActiveKeys] = useState<string[]>([]);
  const [activeMouseHoverKey, setActiveMouseHoverKey] = useState('');

  const { data, entities, total, relativePercentage, latestData } =
    useMemo(() => {
      return getGraphDataByEntityType(
        pageViewsByEntities,
        DataInsightChartType.PageViewsByEntities
      );
    }, [pageViewsByEntities]);
  const sortedEntitiesByValue = useMemo(() => {
    return sortEntityByValue(entities, latestData);
  }, [entities, latestData]);

  const { t } = useTranslation();
  const startRequest = useLatestRequest();
  const palette = useChartPalette();

  const series = useMemo(
    () =>
      getDataInsightLineSeries({
        keys: sortedEntitiesByValue,
        palette,
        activeKeys,
        hoverKey: activeMouseHoverKey,
      }),
    [sortedEntitiesByValue, palette, activeKeys, activeMouseHoverKey]
  );
  const tooltip = useMemo(
    () => getDataInsightTooltip<PageViewsRow>({ timeKey: 'timestampValue' }),
    []
  );

  const fetchPageViewsByEntities = async () => {
    const isLatest = startRequest();
    setIsLoading(true);
    setIsRefused(false);
    try {
      const params = {
        ...chartFilter,
        dataInsightChartName: DataInsightChartType.PageViewsByEntities,
        dataReportIndex: DataReportIndex.WebAnalyticEntityViewReportDataIndex,
      };
      const response = await getAggregateChartData(params);

      if (isLatest()) {
        setPageViewsByEntities(response.data ?? []);
      }
    } catch (error) {
      if (isLatest()) {
        setPageViewsByEntities([]);
        setIsRefused(isChartRefusedError(error));
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatest()) {
        setIsLoading(false);
      }
    }
  };

  useEffect(() => {
    fetchPageViewsByEntities();
  }, [chartFilter]);

  if (isLoading || data.length === 0) {
    return (
      <Card className="data-insight-card" data-testid="entity-page-views-card">
        <Card.Header
          title={
            <PageHeader
              data={{
                header: t('label.page-views-by-data-asset-plural'),
                subHeader: t('message.data-insight-page-views'),
              }}
            />
          }
        />
        <Card.Content>
          {isLoading ? (
            <SkeletonParagraph rows={4} />
          ) : (
            <ChartEmptyState isRefused={isRefused} />
          )}
        </Card.Content>
      </Card>
    );
  }

  return (
    <Card
      className="data-insight-card data-insight-card-chart"
      data-testid="entity-page-views-card"
      id={DataInsightChartType.PageViewsByEntities}>
      <Card.Content>
        {isLoading ? (
          <SkeletonParagraph rows={4} />
        ) : (
          <Grid className="layout-row layout-grid" style={getLayoutGutter(32)}>
            <Grid.Item
              className="layout-column"
              span={DI_STRUCTURE.leftContainerSpan}>
              <PageHeader
                data={{
                  header: t('label.page-views-by-data-asset-plural'),
                  subHeader: t('message.data-insight-page-views'),
                }}
              />
              <LineChart<PageViewsRow>
                ariaLabel={t('label.page-views-by-data-asset-plural')}
                data={data}
                height={GRAPH_HEIGHT}
                legend={HIDDEN_CHART_LEGEND}
                series={series}
                tooltip={tooltip}
                xKey="timestamp"
              />
            </Grid.Item>
            <Grid.Item
              className="layout-column"
              span={DI_STRUCTURE.rightContainerSpan}>
              <TotalEntityInsightSummary
                allowFilter
                activeKeys={activeKeys}
                entities={sortedEntitiesByValue}
                latestData={latestData}
                relativePercentage={relativePercentage}
                selectedDays={selectedDays}
                total={total}
                onActiveKeyMouseHover={(entity) =>
                  setActiveMouseHoverKey(entity)
                }
                onActiveKeysUpdate={(entities) => setActiveKeys(entities)}
              />
            </Grid.Item>
          </Grid>
        )}
      </Card.Content>
    </Card>
  );
};

export default PageViewsByEntitiesChart;
