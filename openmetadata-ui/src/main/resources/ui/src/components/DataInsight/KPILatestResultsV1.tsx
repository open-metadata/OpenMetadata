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
  Box,
  Grid,
  ProgressBar,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  chartColor,
  hexToRgba,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';
import {
  CheckCircle,
  InfoCircle,
} from '@openmetadata/ui-core-components/icons';
import { toNumber } from 'lodash';
import { FC, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { KpiTargetType } from '../../generated/api/dataInsight/kpi/createKpiRequest';
import { UIKpiResult } from '../../interface/data-insight.interface';
import { getKpiResultFeedback } from '../../utils/DataInsightUtils';
import { getDaysRemaining } from '../../utils/date-time/DateTimeUtils';
import './kpi-latest-results.less';

interface Props {
  kpiLatestResultsRecord: Record<string, UIKpiResult>;
}

const KPILatestResultsV1: FC<Props> = ({ kpiLatestResultsRecord }) => {
  const { t } = useTranslation();
  const palette = useChartPalette();
  const { latestResultsList } = useMemo(() => {
    return { latestResultsList: Object.entries(kpiLatestResultsRecord) };
  }, [kpiLatestResultsRecord]);

  return (
    <Box
      inline
      align="stretch"
      className="layout-space w-full p-t-lg p-r-xs"
      data-testid="kpi-latest-result-container"
      direction="col"
      gap={12}
      itemClassName="layout-space-item">
      {latestResultsList.map((result, index) => {
        const name = result[0];
        const resultData = result[1];

        const isPercentage = resultData.metricType === KpiTargetType.Percentage;

        const targetResult = resultData.targetResult[0];

        const targetValue = toNumber(targetResult.value);
        const targetMetValue = toNumber(resultData.target);

        const targetPercentValue = isPercentage
          ? targetValue.toFixed(2)
          : targetValue;
        const targetMetPercentValue = isPercentage
          ? targetMetValue.toFixed(2)
          : targetMetValue;

        const suffix = isPercentage ? '%' : '';

        const currentProgress = (targetValue / targetMetValue) * 100;

        const daysLeft = getDaysRemaining(resultData.endDate);

        const isTargetMet = targetResult.targetMet;
        const seriesColor = chartColor(palette, index);
        const backgroundColor = hexToRgba(seriesColor, 0.1);

        return (
          <Grid
            className="layout-row layout-grid"
            data-testid={name}
            key={name}>
            <Grid.Item className="layout-column d-flex items-center" span={24}>
              <div
                className="kpi-days-section"
                style={{
                  backgroundColor,
                  color: seriesColor,
                }}>
                {isTargetMet ? (
                  <>
                    <Typography
                      className="days-remaining"
                      data-testid="kpi-success">
                      <CheckCircle className="tw:shrink-0" size={20} />
                    </Typography>
                  </>
                ) : (
                  <>
                    <Typography
                      className="days-remaining"
                      data-testid="kpi-days-remaining">
                      {daysLeft <= 0 ? 0 : daysLeft}
                    </Typography>
                    <Typography className="days-left">
                      {t('label.day-left', { day: 'days' })}
                    </Typography>
                  </>
                )}
              </div>
              <div className="m-l-sm flex-1">
                <Box
                  inline
                  align="center"
                  className="layout-space layout-space-horizontal w-full justify-between"
                  gap={2}
                  itemClassName="layout-space-item">
                  <Typography className="text-xs">
                    {resultData.displayName ?? name}
                  </Typography>
                  {daysLeft < 0 || isTargetMet ? (
                    <Tooltip
                      arrow
                      excludeTriggerFromTabOrder
                      placement="bottom"
                      title={getKpiResultFeedback(
                        daysLeft,
                        Boolean(isTargetMet),
                        resultData
                      )}
                      triggerClassName="tw:inline-flex">
                      <InfoCircle
                        className="tw:shrink-0"
                        data-testid="kpi-result-info"
                        size={14}
                      />
                    </Tooltip>
                  ) : null}
                </Box>
                <div>
                  <ProgressBar
                    className="tw:h-1.5"
                    color={seriesColor}
                    value={Math.min(
                      100,
                      Math.max(0, Number(currentProgress) || 0)
                    )}
                  />
                </div>
                <div className="d-flex justify-space-between">
                  <div className="flex-1">
                    <Typography className="text-xs">
                      {targetPercentValue}
                      {suffix}
                    </Typography>
                  </div>
                  <div>
                    <Typography className="text-xs">
                      {targetMetPercentValue}
                      {suffix}
                    </Typography>
                  </div>
                </div>
              </div>
            </Grid.Item>
          </Grid>
        );
      })}
    </Box>
  );
};

export default KPILatestResultsV1;
