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
  Button,
  Card,
  Grid,
  SkeletonParagraph,
} from '@openmetadata/ui-core-components';
import {
  LineChart,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';
import { ChevronRight } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import {
  first,
  get,
  groupBy,
  includes,
  last,
  omit,
  reduce,
  round,
  sortBy,
  startCase,
  toLower,
} from 'lodash';
import { ReactNode, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  DI_STRUCTURE,
  GRAPH_HEIGHT,
} from '../../constants/DataInsight.constants';
import {
  INCOMPLETE_DESCRIPTION_ADVANCE_SEARCH_FILTER,
  NO_OWNER_ADVANCE_SEARCH_FILTER,
} from '../../constants/explore.constants';
import { useLatestRequest } from '../../hooks/common/useLatestRequest';
import { getLayoutGutter } from '../../utils/common/layout.utils';

import { SystemChartType } from '../../enums/DataInsight.enum';
import { SearchIndex } from '../../enums/search.enum';
import { DataInsightChart } from '../../generated/api/dataInsight/kpi/createKpiRequest';
import {
  DataInsightCustomChartResult,
  getChartPreviewByName,
} from '../../rest/DataInsightAPI';
import {
  axisTickFormatter,
  updateActiveChartFilter,
} from '../../utils/ChartUtils';
import {
  dataInsightColor,
  getDataInsightLineSeries,
  getDataInsightTooltip,
  HIDDEN_CHART_LEGEND,
} from '../../utils/DataInsightChartUtils';
import {
  getQueryFilterForDataInsightChart,
  isChartRefusedError,
  isPercentageSystemGraph,
} from '../../utils/DataInsightPureUtils';
import { customFormatDateTime } from '../../utils/date-time/DateTimeUtils';
import { getExplorePath } from '../../utils/RouterUtils';
import searchClassBase from '../../utils/SearchClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import Searchbar from '../common/SearchBarComponent/SearchBar.component';
import PageHeader from '../PageHeader/PageHeader.component';
import { ChartEmptyState } from './ChartEmptyState/ChartEmptyState';
import { isCardRefused } from './DataInsightChartCard.utils';
import DataInsightProgressBar from './DataInsightProgressBar';
import { useDataInsightProvider } from './DataInsightProvider/DataInsightProvider';
import EntitySummaryProgressBar from './EntitySummaryProgressBar.component';
interface DataInsightChartCardProps {
  type: SystemChartType;
  header: ReactNode;
  subHeader: ReactNode;
  listAssets?: boolean;
  /**
   * The `total_data_assets` series, fetched once by the parent tab and shared
   * by the cards that read it. `undefined` while it is loading, `null` when
   * the request failed.
   */
  totalAssets?: DataInsightCustomChartResult | null;
  /** The shared `total_data_assets` request was refused for the caller. */
  totalAssetsRefused?: boolean;
}

const EMPTY_CHART_RESULT: DataInsightCustomChartResult = { results: [] };

const ABSOLUTE_VALUES_CHART: Partial<Record<SystemChartType, SystemChartType>> =
  {
    [SystemChartType.PercentageOfServiceWithDescription]:
      SystemChartType.NumberOfDataAssetWithDescription,
    [SystemChartType.PercentageOfDataAssetWithDescription]:
      SystemChartType.NumberOfDataAssetWithDescription,
    [SystemChartType.PercentageOfServiceWithOwner]:
      SystemChartType.NumberOfDataAssetWithOwner,
    [SystemChartType.PercentageOfDataAssetWithOwner]:
      SystemChartType.NumberOfDataAssetWithOwner,
  };

interface AbsoluteValuesResult {
  results: Array<{ count: number; day: number }>;
}

type FinalDataPoint = Record<string, number>;

const computeTotalDataAssetsChange = (
  latestData: Record<string, number>,
  finalData: FinalDataPoint[]
): number => {
  const lastValue = reduce(latestData, (acc, value) => acc + value, 0);
  const firstValue = reduce(
    omit(first(finalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );

  return firstValue ? ((lastValue - firstValue) / firstValue) * 100 : 0;
};

const computeTotalDataAssetsByTierChange = (
  latestData: Record<string, number>,
  finalData: FinalDataPoint[],
  timeStampResults: Record<string, DataInsightCustomChartResult['results']>
): number => {
  const lastTotalAssetsValue = reduce(
    latestData,
    (acc, value) => acc + value,
    0
  );
  const firstTotalAssetsValue = reduce(
    omit(first(finalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );

  const tierGraphResults = Object.entries(timeStampResults).map(
    ([key, value]) => {
      const keys = value
        .filter((curr) => curr.group !== 'NoTier')
        .reduce((acc, curr) => {
          return { ...acc, [curr.group ?? 'count']: curr.count };
        }, {});

      return {
        day: +key,
        ...keys,
      };
    }
  );

  const tierFinalData = sortBy(tierGraphResults, 'day');

  const lastAbsoluteValue = reduce(
    omit(last(tierFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );
  const firstAbsoluteValue = reduce(
    omit(first(tierFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );

  const firstPercentValue = firstTotalAssetsValue
    ? (firstAbsoluteValue / firstTotalAssetsValue) * 100
    : 0;
  const lastPercentValue = lastTotalAssetsValue
    ? (lastAbsoluteValue / lastTotalAssetsValue) * 100
    : 0;

  return lastPercentValue - firstPercentValue;
};

const computeDefaultChange = (
  totalAssetsResultsInput: DataInsightCustomChartResult['results'],
  absoluteValuesResultsInput: AbsoluteValuesResult['results']
): number => {
  const totalAssetsResults = totalAssetsResultsInput ?? [];
  const totalAssetsTimeStampResults = groupBy(totalAssetsResults, 'day');

  const totalAssetsGraphResults = Object.entries(
    totalAssetsTimeStampResults
  ).map(([key, value]) => {
    const keys = value.reduce((acc, curr) => {
      return { ...acc, [curr.group ?? 'count']: curr.count };
    }, {});

    return {
      day: +key,
      ...keys,
    };
  });

  const totalAssetsFinalData = sortBy(totalAssetsGraphResults, 'day');

  const lastTotalAssetsValue = reduce(
    omit(last(totalAssetsFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );
  const firstTotalAssetsValue = reduce(
    omit(first(totalAssetsFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );

  const absoluteValuesResults = absoluteValuesResultsInput ?? [];
  const absoluteValuesFinalData = sortBy(absoluteValuesResults, 'day');

  const lastAbsoluteValue = reduce(
    omit(last(absoluteValuesFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );
  const firstAbsoluteValue = reduce(
    omit(first(absoluteValuesFinalData) ?? {}, 'day'),
    (acc, value) => acc + value,
    0
  );

  const firstPercentValue = firstTotalAssetsValue
    ? (firstAbsoluteValue / firstTotalAssetsValue) * 100
    : 0;
  const lastPercentValue = lastTotalAssetsValue
    ? (lastAbsoluteValue / lastTotalAssetsValue) * 100
    : 0;

  return lastPercentValue - firstPercentValue;
};

const RIGHT_SIDE_PANEL_LABEL_CONFIG: Partial<
  Record<SystemChartType, { key: string; entityKey: string }>
> = {
  [SystemChartType.TotalDataAssets]: {
    key: 'label.total-entity',
    entityKey: 'label.asset-plural',
  },
  [SystemChartType.PercentageOfServiceWithDescription]: {
    key: 'label.completed-entity',
    entityKey: 'label.description',
  },
  [SystemChartType.PercentageOfDataAssetWithDescription]: {
    key: 'label.completed-entity',
    entityKey: 'label.description',
  },
  [SystemChartType.PercentageOfDataAssetWithOwner]: {
    key: 'label.assigned-entity',
    entityKey: 'label.owner',
  },
  [SystemChartType.PercentageOfServiceWithOwner]: {
    key: 'label.assigned-entity',
    entityKey: 'label.owner',
  },
  [SystemChartType.TotalDataAssetsByTier]: {
    key: 'label.assigned-entity',
    entityKey: 'label.tier',
  },
};

const getChartLoadingState = (
  isLoading: boolean,
  isKpiLoading: boolean,
  resultsLength: number
): boolean => isLoading || isKpiLoading || resultsLength === 0;

/**
 * The total-assets card draws the shared totals. Percentage cards derive their
 * change from them, so they wait for the totals and fall back to the empty
 * state if they failed, rather than showing a 0 change.
 */
const getCardDataState = ({
  type,
  totalAssets,
  fetchedChartData,
  isFetching,
}: {
  type: SystemChartType;
  totalAssets: DataInsightChartCardProps['totalAssets'];
  fetchedChartData: DataInsightCustomChartResult;
  isFetching: boolean;
}) => {
  const isTotalAssetsChart = type === SystemChartType.TotalDataAssets;
  const usesTotalAssets =
    isTotalAssetsChart || ABSOLUTE_VALUES_CHART[type] !== undefined;
  const totalAssetsFailed = usesTotalAssets && totalAssets === null;

  return {
    chartData:
      isTotalAssetsChart || totalAssetsFailed
        ? totalAssets ?? EMPTY_CHART_RESULT
        : fetchedChartData,
    isLoading:
      (usesTotalAssets && totalAssets === undefined) ||
      (!isTotalAssetsChart && isFetching),
  };
};

const getProgressBarSuffix = (
  isPercentageGraph: boolean,
  type: SystemChartType
): string =>
  isPercentageGraph || type === SystemChartType.TotalDataAssetsByTier
    ? '%'
    : '';

interface ExploreAssetsLinkProps {
  type: SystemChartType;
  tabsInfo: ReturnType<typeof searchClassBase.getTabsInfo>;
  t: ReturnType<typeof useTranslation>['t'];
}

const ExploreAssetsLink = ({ type, tabsInfo, t }: ExploreAssetsLinkProps) => {
  const isDescriptionType =
    type === SystemChartType.PercentageOfDataAssetWithDescription;

  return (
    <Grid.Item className="layout-column d-flex justify-end" span={24}>
      <Button
        color="tertiary"
        data-testid={`explore-asset-with-no-${
          isDescriptionType ? 'description' : 'owner'
        }`}
        href={getExplorePath({
          tab: tabsInfo[SearchIndex.TABLE].path,
          isPersistFilters: true,
          extraParameters: {
            queryFilter: JSON.stringify(
              isDescriptionType
                ? INCOMPLETE_DESCRIPTION_ADVANCE_SEARCH_FILTER
                : NO_OWNER_ADVANCE_SEARCH_FILTER
            ),
          },
        })}
        iconTrailing={ChevronRight}
        size="xs">
        {t('label.explore-asset-plural-with-type', {
          type: isDescriptionType
            ? t('label.no-description')
            : t('label.no-owner'),
        })}
      </Button>
    </Grid.Item>
  );
};

export const DataInsightChartCard = ({
  type,
  header,
  subHeader,
  listAssets,
  totalAssets,
  totalAssetsRefused,
}: DataInsightChartCardProps) => {
  const tabsInfo = searchClassBase.getTabsInfo();
  const isTotalAssetsChart = type === SystemChartType.TotalDataAssets;
  const [fetchedChartData, setFetchedChartData] =
    useState<DataInsightCustomChartResult>(EMPTY_CHART_RESULT);
  const [absoluteValues, setAbsoluteValues] = useState<AbsoluteValuesResult>({
    results: [],
  });
  const [isFetching, setIsFetching] = useState<boolean>(!isTotalAssetsChart);
  const [isOwnChartRefused, setIsOwnChartRefused] = useState<boolean>(false);
  const isRefused = isCardRefused({
    isTotalAssetsChart,
    usesTotalAssets:
      isTotalAssetsChart || ABSOLUTE_VALUES_CHART[type] !== undefined,
    isOwnChartRefused,
    totalAssetsRefused: Boolean(totalAssetsRefused),
  });
  const { chartData, isLoading } = getCardDataState({
    type,
    totalAssets,
    fetchedChartData,
    isFetching,
  });
  const [activeKeys, setActiveKeys] = useState<string[]>([]);
  const [activeMouseHoverKey, setActiveMouseHoverKey] = useState('');
  const [searchEntityKeyWord, setSearchEntityKeyWord] = useState('');
  const {
    chartFilter,
    selectedDaysFilter: selectedDays,
    kpi,
    entitiesSummary,
  } = useDataInsightProvider();
  const isPercentageGraph = isPercentageSystemGraph(type);
  const palette = useChartPalette();

  const {
    rankedEntities,
    rightSideEntityList,
    latestData,
    graphData,
    changeInValue,
  } = useMemo(() => {
    let changeInValue = 0;

    const results = chartData.results ?? [];
    const timeStampResults = groupBy(results, 'day');

    const graphResults = Object.entries(timeStampResults).map(
      ([key, value]) => {
        const keys = value.reduce((acc, curr) => {
          return { ...acc, [curr.group ?? 'count']: curr.count };
        }, {});

        return {
          day: +key,
          ...keys,
        };
      }
    );

    const finalData = sortBy(graphResults, 'day');

    const latestData: Record<string, number> = omit(
      last(finalData ?? {}),
      'day'
    );

    const uniqueLabels = Object.entries(latestData)
      .sort(([, valueA], [, valueB]) => valueB - valueA)
      .map(([key]) => key);

    if (type === SystemChartType.TotalDataAssets) {
      changeInValue = computeTotalDataAssetsChange(latestData, finalData);
    } else if (type === SystemChartType.TotalDataAssetsByTier) {
      // TotalDataAssetsByTier when Considering NoTier as well it has the TotalAssets
      changeInValue = computeTotalDataAssetsByTierChange(
        latestData,
        finalData,
        timeStampResults
      );
    } else {
      // Process TotalAssets and Absolute Values
      changeInValue = computeDefaultChange(
        totalAssets?.results ?? [],
        absoluteValues.results
      );
    }

    return {
      rankedEntities: uniqueLabels,
      rightSideEntityList: uniqueLabels.filter((entity) =>
        includes(toLower(entity), toLower(searchEntityKeyWord))
      ),
      latestData,
      graphData: finalData,
      changeInValue,
    };
  }, [
    type,
    chartData.results,
    totalAssets?.results,
    absoluteValues.results,
    searchEntityKeyWord,
  ]);

  const targetValue = useMemo(() => {
    if (
      [
        SystemChartType.PercentageOfDataAssetWithDescription,
        SystemChartType.PercentageOfDataAssetWithOwner,
        SystemChartType.PercentageOfServiceWithDescription,
        SystemChartType.PercentageOfServiceWithOwner,
      ].includes(type)
    ) {
      const kpiChart = [
        SystemChartType.PercentageOfDataAssetWithDescription,
        SystemChartType.PercentageOfServiceWithDescription,
      ].includes(type)
        ? DataInsightChart.PercentageOfDataAssetWithDescriptionKpi
        : DataInsightChart.PercentageOfDataAssetWithOwnerKpi;

      return kpi.data.find((value) => value.dataInsightChart.name === kpiChart)
        ?.targetValue;
    }

    return undefined;
  }, [kpi.data, type]);

  const totalValue = useMemo(() => {
    let data = { results: [{ count: 0 }] };
    switch (type) {
      case SystemChartType.TotalDataAssets:
        data = entitiesSummary[SystemChartType.TotalDataAssetsSummaryCard];

        break;

      case SystemChartType.PercentageOfDataAssetWithDescription:
      case SystemChartType.PercentageOfServiceWithDescription:
        data =
          entitiesSummary[SystemChartType.DataAssetsWithDescriptionSummaryCard];

        break;
      case SystemChartType.PercentageOfDataAssetWithOwner:
      case SystemChartType.PercentageOfServiceWithOwner:
        data = entitiesSummary[SystemChartType.DataAssetsWithOwnerSummaryCard];

        break;
      case SystemChartType.TotalDataAssetsByTier:
        data =
          entitiesSummary[SystemChartType.TotalDataAssetsWithTierSummaryCard];

        break;
    }

    return get(data, 'results.0.count', 0);
  }, [type, entitiesSummary]);

  const { t } = useTranslation();
  const startRequest = useLatestRequest();

  const fetchData = useCallback(async () => {
    const isLatest = startRequest();
    setIsFetching(true);
    setIsOwnChartRefused(false);
    try {
      const params = {
        start: chartFilter.startTs,
        end: chartFilter.endTs,
        filter: getQueryFilterForDataInsightChart(
          chartFilter.team,
          chartFilter.tier
        ),
      };
      const absoluteValuesChart = ABSOLUTE_VALUES_CHART[type];
      const [response, absoluteValuesResponse] = await Promise.all([
        getChartPreviewByName(type, params),
        absoluteValuesChart &&
          getChartPreviewByName(absoluteValuesChart, params),
      ]);
      if (isLatest()) {
        if (absoluteValuesResponse) {
          setAbsoluteValues(absoluteValuesResponse);
        }
        setFetchedChartData(response);
      }
    } catch (error) {
      if (isLatest()) {
        setFetchedChartData(EMPTY_CHART_RESULT);
        setIsOwnChartRefused(isChartRefusedError(error));
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatest()) {
        setIsFetching(false);
      }
    }
  }, [
    startRequest,
    type,
    chartFilter.startTs,
    chartFilter.endTs,
    chartFilter.team,
    chartFilter.tier,
  ]);

  const handleLegendClick = (entity: string) => {
    setActiveKeys((prevActiveKeys) =>
      updateActiveChartFilter(entity, prevActiveKeys)
    );
  };

  const handleLegendMouseEnter = (entity: string) => {
    setActiveMouseHoverKey(entity);
  };
  const handleLegendMouseLeave = () => {
    setActiveMouseHoverKey('');
  };

  useEffect(() => {
    if (!kpi.isLoading && !isTotalAssetsChart) {
      void fetchData();
    }
  }, [fetchData, kpi.isLoading, isTotalAssetsChart]);

  const rightSidePanelLabel = useMemo(() => {
    const config = RIGHT_SIDE_PANEL_LABEL_CONFIG[type];
    if (!config) {
      return '';
    }

    return (
      t(config.key, { entity: t(config.entityKey) }) +
      (isPercentageGraph ? ' %' : '')
    );
  }, [type, isPercentageGraph, t]);

  const series = useMemo(
    () =>
      getDataInsightLineSeries({
        keys: rankedEntities,
        palette,
        activeKeys,
        hoverKey: activeMouseHoverKey,
        visibleKeys: rightSideEntityList,
      }),
    [
      rankedEntities,
      palette,
      activeKeys,
      activeMouseHoverKey,
      rightSideEntityList,
    ]
  );
  const xAxis = useMemo(
    () => ({
      formatter: (value: string | number) =>
        customFormatDateTime(Number(value), 'MMM dd'),
    }),
    []
  );
  const yAxis = useMemo(
    () =>
      isPercentageGraph
        ? {
            formatter: (value: string | number) =>
              axisTickFormatter(Number(value), '%'),
          }
        : undefined,
    [isPercentageGraph]
  );
  const tooltip = useMemo(
    () =>
      getDataInsightTooltip<FinalDataPoint>({
        timeKey: 'day',
        isPercentage: isPercentageGraph,
      }),
    [isPercentageGraph]
  );

  if (
    getChartLoadingState(isLoading, kpi.isLoading, chartData.results.length)
  ) {
    return (
      <Card className="data-insight-card" id={type}>
        <Card.Header
          title={
            <PageHeader
              data={{
                header,
                subHeader: t('message.field-insight', {
                  field: t('label.description-lowercase'),
                }),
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
      data-testid={`${type}-graph`}
      id={type}>
      <Card.Content>
        <Grid className="layout-row layout-grid" style={getLayoutGutter(32)}>
          <Grid.Item
            className="layout-column"
            span={DI_STRUCTURE.leftContainerSpan}>
            <PageHeader
              data={{
                header,
                subHeader,
              }}
            />
            <div className="m-t-lg" id={`${type}-graph`}>
              <LineChart
                ariaLabel={typeof header === 'string' ? header : type}
                data={graphData}
                height={GRAPH_HEIGHT}
                legend={HIDDEN_CHART_LEGEND}
                series={series}
                tooltip={tooltip}
                xAxis={xAxis}
                xKey="day"
                yAxis={yAxis}
              />
            </div>
          </Grid.Item>
          <Grid.Item
            className="layout-column"
            span={DI_STRUCTURE.rightContainerSpan}>
            <Grid
              className="layout-row layout-grid"
              style={getLayoutGutter(8, 16)}>
              <Grid.Item className="layout-column" span={24}>
                <DataInsightProgressBar
                  changeInValue={changeInValue}
                  duration={selectedDays}
                  label={rightSidePanelLabel}
                  progress={round(totalValue, 2)}
                  showProgress={isPercentageGraph}
                  suffix={getProgressBarSuffix(isPercentageGraph, type)}
                  target={targetValue}
                />
              </Grid.Item>
              <Grid.Item className="layout-column" span={24}>
                <Searchbar
                  removeMargin
                  searchValue={searchEntityKeyWord}
                  onSearch={setSearchEntityKeyWord}
                />
              </Grid.Item>
              <Grid.Item
                className="layout-column chart-card-right-panel-container"
                span={24}>
                <Grid
                  className="layout-row layout-grid"
                  style={getLayoutGutter(8, 8)}>
                  {rightSideEntityList.map((entity) => {
                    return (
                      <Grid.Item
                        className="layout-column entity-summary-container"
                        key={entity}
                        span={24}
                        onClick={() => handleLegendClick(entity)}
                        onMouseEnter={() => handleLegendMouseEnter(entity)}
                        onMouseLeave={handleLegendMouseLeave}>
                        <EntitySummaryProgressBar
                          entity={startCase(entity)}
                          isActive={
                            activeKeys.length
                              ? activeKeys.includes(entity)
                              : true
                          }
                          label={`${round(latestData[entity] ?? 0, 2)}${
                            isPercentageGraph ? '%' : ''
                          }`}
                          pluralize={
                            ![
                              SystemChartType.TotalDataAssetsByTier,
                              SystemChartType.PercentageOfServiceWithDescription,
                              SystemChartType.PercentageOfServiceWithOwner,
                            ].includes(type)
                          }
                          progress={latestData[entity]}
                          strokeColor={dataInsightColor(
                            palette,
                            rankedEntities,
                            entity
                          )}
                        />
                      </Grid.Item>
                    );
                  })}
                </Grid>
              </Grid.Item>
              {activeKeys.length > 0 && (
                <Grid.Item className="layout-column flex justify-end" span={24}>
                  <Button color="link-color" onClick={() => setActiveKeys([])}>
                    {t('label.clear')}
                  </Button>
                </Grid.Item>
              )}
            </Grid>
          </Grid.Item>
          {listAssets && (
            <ExploreAssetsLink t={t} tabsInfo={tabsInfo} type={type} />
          )}
        </Grid>
      </Card.Content>
    </Card>
  );
};
