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
import { Typography } from '@openmetadata/ui-core-components';
import { PieChart } from '@openmetadata/ui-core-components/charts';
import { ChartData } from './SummaryPanel.interface';

export interface SummaryDonutProps {
  /** Accessible name of the chart, e.g. the card title. Translated by the caller. */
  ariaLabel: string;
  chartData: ChartData[];
  percentage: number | string;
  paddingAngle?: number;
  size?: number;
}

const LEGEND_HIDDEN = { show: false };
// The donut shrinks with a narrow card, so the radii are percentages of the
// rendered width. ECharts grows a hovered slice by 5px plus a 1px stroke:
// 85% keeps that 6px margin down to the 80px minimum width (40px * 15%).
const MIN_WIDTH = 80;
const OUTER_RADIUS_PERCENT = 85;
// The centre label shrinks with the ring (cqw of the donut's width) so a
// "33.33%" label stays inside the hole, which is 63.75% of that width.
const LABEL_CQW = 13.5;

/**
 * Donut ring (grey track + coloured data) with a centred percentage. Shared by
 * the OSS SummaryPieChartCard and the AI DqSummaryPanel so both render the same
 * chart; `size` scales the ring and the centre label.
 */
export const SummaryDonut = ({
  ariaLabel,
  chartData,
  percentage,
  paddingAngle = 0,
  size = 120,
}: SummaryDonutProps) => {
  const labelFontSize = `min(${Math.round(size * 0.135)}px, ${LABEL_CQW}cqw)`;

  return (
    <div
      className="tw:@container"
      style={{ width: size, minWidth: Math.min(size, MIN_WIDTH) }} // style-guard-allow: sized from the size prop
    >
      <PieChart
        track
        ariaLabel={ariaLabel}
        centerLabel={
          <Typography
            className="tw:text-primary"
            style={{ fontSize: labelFontSize }} // style-guard-allow: scales with the size prop
            weight="semibold">
            {percentage}
          </Typography>
        }
        data={chartData}
        height={size}
        innerRadius={`${OUTER_RADIUS_PERCENT * 0.75}%`}
        legend={LEGEND_HIDDEN}
        outerRadius={`${OUTER_RADIUS_PERCENT}%`}
        padAngle={paddingAngle}
      />
    </div>
  );
};

export default SummaryDonut;
