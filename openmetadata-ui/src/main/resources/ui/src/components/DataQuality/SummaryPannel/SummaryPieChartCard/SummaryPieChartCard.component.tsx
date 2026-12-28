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
  Box,
  Card,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  chartColor,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';
import classNames from 'classnames';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import { SummaryDonut } from '../SummaryDonut.component';
import { SummaryPieChartCardProps } from '../SummaryPanel.interface';

const SummaryPieChartCard = ({
  title,
  value,
  percentage,
  chartData,
  isLoading = false,
  showLegends = false,
  paddingAngle = 0,
  iconData,
}: SummaryPieChartCardProps) => {
  const palette = useChartPalette();
  if (isLoading) {
    return (
      <Card className="pie-chart-summary-panel tw:@container tw:h-full tw:min-w-0">
        <Card.Content>
          <Skeleton height={88} width="100%" />
        </Card.Content>
      </Card>
    );
  }

  return (
    <Card className="pie-chart-summary-panel tw:@container tw:h-full tw:min-w-0">
      <Card.Content>
        {/* Below 320px the Total Tests row (title, legend, 80px donut) no
            longer fits, so the card stacks. Otherwise the title wraps first
            (shrink-100) and the donut only shrinks once it has. */}
        <Box
          align="center"
          className="tw:@max-xs:flex-col tw:@max-xs:items-stretch"
          gap={4}
          justify="between">
          <Box className="tw:shrink-100" direction="col" gap={2}>
            <div className="summary-title-row tw:mr-2 tw:flex tw:items-center tw:gap-2 tw:@max-md:flex-col tw:@max-md:items-start">
              {iconData && (
                <div
                  className={classNames(
                    'icon-container tw:flex tw:size-8 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:bg-utility-gray-100 tw:*:size-5',
                    iconData.className
                  )}>
                  {iconData.icon}
                </div>
              )}
              <Typography
                className="tw:text-secondary"
                size="text-md"
                weight="medium">
                {title}
              </Typography>
            </div>
            <Typography size="text-xl" weight="semibold">
              {formatNumberWithComma(value)}
            </Typography>
          </Box>

          <Box align="center" className="tw:min-w-0" gap={4}>
            {showLegends && (
              <Box direction="col" gap={1}>
                {chartData.map((item, index) => {
                  const backgroundColor = chartColor(
                    palette,
                    index,
                    item.status
                  );

                  return (
                    <Box align="center" gap={2} key={item.name}>
                      <span
                        className="legend-dot tw:size-2.5 tw:shrink-0 tw:rounded-full"
                        style={{ backgroundColor }} // style-guard-allow: per-series chart palette colour
                      />
                      <Typography
                        className="tw:text-tertiary"
                        size="text-sm"
                        weight="medium">
                        {item.name}{' '}
                        <span className="tw:font-semibold tw:text-primary">
                          {formatNumberWithComma(item.value)}
                        </span>
                      </Typography>
                    </Box>
                  );
                })}
              </Box>
            )}

            <SummaryDonut
              ariaLabel={title}
              chartData={chartData}
              paddingAngle={paddingAngle}
              percentage={percentage}
            />
          </Box>
        </Box>
      </Card.Content>
    </Card>
  );
};

export default SummaryPieChartCard;
