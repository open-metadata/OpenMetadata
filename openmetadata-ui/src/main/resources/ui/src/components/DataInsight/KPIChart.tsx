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
  Button,
  Card,
  Grid,
  SkeletonParagraph,
} from '@openmetadata/ui-core-components';
import {
  chartColor,
  ChartSeries,
  LineChart,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isEmpty, isUndefined, round } from 'lodash';
import { FC, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../constants/constants';
import {
  DI_STRUCTURE,
  GRAPH_HEIGHT,
} from '../../constants/DataInsight.constants';
import {
  Kpi,
  KpiResult,
  KpiTargetType,
} from '../../generated/dataInsight/kpi/kpi';
import {
  ChartFilter,
  UIKpiResult,
} from '../../interface/data-insight.interface';
import { DataInsightCustomChartResult } from '../../rest/DataInsightAPI';
import { getLatestKpiResult, getListKpiResult } from '../../rest/KpiAPI';
import { getLayoutGutter } from '../../utils/common/layout.utils';
import { getDataInsightTooltip } from '../../utils/DataInsightChartUtils';
import { formatDate } from '../../utils/date-time/DateTimeUtils';
import {
  buildKpiChartRows,
  getKPIChartType,
  KpiChartRow,
} from '../../utils/KPI/KPIUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import NoDataPlaceholder from '../common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../common/EmptyPlaceholder/PermissionPlaceholder';
import PageHeader from '../PageHeader/PageHeader.component';
import './data-insight-detail.less';
import { EmptyGraphPlaceholder } from './EmptyGraphPlaceholder';
import KPILatestResultsV1 from './KPILatestResultsV1';

interface Props {
  chartFilter: ChartFilter;
  kpiList: Array<Kpi>;
  isKpiLoading: boolean;
  viewKPIPermission: boolean;
  createKPIPermission: boolean;
}

const KPIChart: FC<Props> = ({
  chartFilter,
  kpiList,
  viewKPIPermission,
  createKPIPermission,
  isKpiLoading,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const palette = useChartPalette();

  const [kpiResults, setKpiResults] = useState<
    Record<string, DataInsightCustomChartResult['results']>
  >({});
  const [kpiLatestResults, setKpiLatestResults] =
    useState<Record<string, UIKpiResult>>();
  const [isLoading, setIsLoading] = useState<boolean>(false);

  const handleAddKpi = () => navigate(ROUTES.ADD_KPI);

  const getKPIResult = async (kpi: Kpi) => {
    const response = await getListKpiResult(kpi.fullyQualifiedName ?? '', {
      startTs: chartFilter.startTs,
      endTs: chartFilter.endTs,
    });

    return { name: kpi.name, data: response.results };
  };

  const fetchKpiResults = async () => {
    setIsLoading(true);
    try {
      const promises = kpiList.map(getKPIResult);
      const responses = await Promise.allSettled(promises);
      const kpiResultsList: Record<
        string,
        DataInsightCustomChartResult['results']
      > = {};

      responses.forEach((response) => {
        if (response.status === 'fulfilled') {
          kpiResultsList[response.value.name] = response.value.data;
        }
      });

      setKpiResults(kpiResultsList);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  const fetchKpiLatestResults = async () => {
    setIsLoading(true);
    try {
      const promises = kpiList.map((kpi) =>
        getLatestKpiResult(kpi.fullyQualifiedName ?? '')
      );
      const responses = await Promise.allSettled(promises);

      const latestResults = responses.reduce((previous, curr) => {
        if (curr.status === 'fulfilled') {
          const resultValue: KpiResult = curr.value;
          const kpiName = resultValue.kpiFqn ?? '';

          // get the current kpi
          const kpi = kpiList.find((k) => k.fullyQualifiedName === kpiName);

          // get the kpiTarget
          const kpiTarget = kpi?.targetValue;

          if (!isUndefined(kpi) && !isUndefined(kpiTarget)) {
            return {
              ...previous,
              [kpiName]: {
                ...resultValue,
                target: kpiTarget,
                metricType: kpi?.metricType as KpiTargetType,
                startDate: kpi?.startDate,
                endDate: kpi?.endDate,
                displayName: kpi.displayName?.trim() || kpi.name,
                chartType: getKPIChartType(
                  kpi.dataInsightChart?.fullyQualifiedName
                ),
              },
            };
          }
        }

        return previous;
      }, {} as Record<string, UIKpiResult>);

      setKpiLatestResults(latestResults);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  const mapKPIMetricType = useMemo(() => {
    return kpiList.reduce(
      (acc, kpi) => {
        acc[kpi.fullyQualifiedName ?? ''] = kpi.metricType;

        return acc;
      },

      {} as Record<string, KpiTargetType>
    );
  }, [kpiList]);

  const kpiNames = useMemo(() => Object.keys(kpiResults), [kpiResults]);

  const rows = useMemo(() => buildKpiChartRows(kpiResults), [kpiResults]);

  const series = useMemo<ChartSeries[]>(() => {
    const labels = kpiNames.map(
      (key) =>
        kpiList.find((kpi) => kpi.name === key)?.displayName?.trim() || key
    );
    // The legend toggles lines by label and the tooltip formats by it, so
    // labels must be unique. A shared display name gets the KPI's name added;
    // if that still matches another label, every line uses its KPI name.
    const suffixed = labels.map((label, index) =>
      labels.indexOf(label) === labels.lastIndexOf(label)
        ? label
        : `${label} (${kpiNames[index]})`
    );
    const names =
      new Set(suffixed).size === suffixed.length ? suffixed : kpiNames;

    return kpiNames.map((key, index) => ({
      key,
      name: names[index],
      color: chartColor(palette, index),
      seriesOption: { connectNulls: true, emphasis: { focus: 'series' } },
    }));
  }, [kpiNames, kpiList, palette]);

  const tooltip = useMemo(() => {
    // The tooltip hands the formatter each line's label, not its key.
    const metricTypeByLabel = Object.fromEntries(
      series.map(({ key, name }) => [name, mapKPIMetricType[key]])
    );

    return getDataInsightTooltip<KpiChartRow>({
      timeKey: 'day',
      valueFormatter: (value, label) =>
        label && metricTypeByLabel[label] === KpiTargetType.Percentage
          ? round(Number(value), 2) + '%'
          : value + '',
    });
  }, [series, mapKPIMetricType]);

  const xAxis = useMemo(
    () => ({
      formatter: (value: string | number) => formatDate(Number(value)),
    }),
    []
  );

  useEffect(() => {
    setKpiResults({});
    setKpiLatestResults(undefined);
  }, [chartFilter]);

  useEffect(() => {
    if (kpiList.length) {
      fetchKpiResults();
      fetchKpiLatestResults();
    }
  }, [kpiList, chartFilter]);

  const hasAtLeastOneData = useMemo(() => {
    return kpiNames.some(
      (key) => kpiResults[key] && kpiResults[key].length > 0
    );
  }, [kpiNames, kpiResults]);

  return (
    <Card
      className="data-insight-card data-insight-card-chart"
      data-testid="kpi-card"
      id="kpi-charts">
      <Card.Header
        title={
          <PageHeader
            data={{
              header: t('label.kpi-title'),
              subHeader: t('message.kpi-subtitle'),
            }}
          />
        }
      />
      <Card.Content>
        {isLoading || isKpiLoading ? (
          <SkeletonParagraph rows={4} />
        ) : (
          <>
            {kpiList.length ? (
              <Grid
                className="layout-row layout-grid"
                style={getLayoutGutter(32)}>
                {hasAtLeastOneData ? (
                  <>
                    <Grid.Item
                      className="layout-column"
                      span={DI_STRUCTURE.leftContainerSpan}>
                      <div id="kpi-chart">
                        <LineChart<KpiChartRow>
                          ariaLabel={t('label.kpi-title')}
                          data={rows}
                          height={GRAPH_HEIGHT}
                          series={series}
                          tooltip={tooltip}
                          xAxis={xAxis}
                          xKey="day"
                        />
                      </div>
                    </Grid.Item>
                    {!isUndefined(kpiLatestResults) &&
                      !isEmpty(kpiLatestResults) && (
                        <Grid.Item
                          className="layout-column"
                          span={DI_STRUCTURE.rightContainerSpan}>
                          <KPILatestResultsV1
                            kpiLatestResultsRecord={kpiLatestResults}
                          />
                        </Grid.Item>
                      )}
                  </>
                ) : (
                  <Grid.Item className="layout-column justify-center" span={24}>
                    {viewKPIPermission ? (
                      <EmptyGraphPlaceholder />
                    ) : (
                      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                        <PermissionPlaceholder
                          data-testid="permission-error-placeholder"
                          permissionValue={t('label.view-entity', {
                            entity: t('label.kpi-uppercase'),
                          })}
                        />
                      </div>
                    )}
                  </Grid.Item>
                )}
              </Grid>
            ) : (
              <div className="tw:relative tw:h-full tw:w-full tw:min-h-60">
                <NoDataPlaceholder
                  data-testid="no-data-placeholder"
                  {...(createKPIPermission && {
                    description: t('message.no-kpi-available-add-new-one'),
                    footer: (
                      <Button
                        color="primary"
                        iconLeading={Plus}
                        onClick={handleAddKpi}>
                        {t('label.add-entity', {
                          entity: t('label.kpi-uppercase'),
                        })}
                      </Button>
                    ),
                  })}
                />
              </div>
            )}
          </>
        )}
      </Card.Content>
    </Card>
  );
};

export default KPIChart;
