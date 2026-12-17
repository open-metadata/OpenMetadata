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
import { Box, Skeleton, Typography } from '@openmetadata/ui-core-components';
import {
  chartColor,
  useChartPalette,
} from '@openmetadata/ui-core-components/charts';
import { formatNumberWithComma } from '../../../utils/NumberUtils';
import { SummaryDonut } from '../../DataQuality/SummaryPannel/SummaryDonut.component';
import {
  SummaryPanelProps,
  TestSummaryCardKey,
} from '../../DataQuality/SummaryPannel/SummaryPanel.interface';
import { useTestSummaryCards } from '../../DataQuality/SummaryPannel/useTestSummaryCards';
import { SEGMENT_STATUS } from './DqSummaryPanel.constants';

const CARD_CLASS =
  'tw:flex-1 tw:min-w-0 tw:@container tw:rounded-xl tw:bg-surface tw:px-6 tw:py-5 tw:shadow-xs tw:outline-1 tw:outline-secondary';

/**
 * App-mode Data Quality summary cards. The card figures come from the shared
 * useTestSummaryCards hook (same source as the classic PieChartSummaryPanel);
 * this component only supplies the untitled-ui card chrome from the 2.0 mock (no
 * icon, brand-blue/semantic palette, borderless donut + inline legend).
 */
const DqSummaryPanel = ({
  testSummary,
  isLoading = false,
}: SummaryPanelProps) => {
  const cards = useTestSummaryCards(testSummary);
  const palette = useChartPalette();

  if (isLoading) {
    return (
      <Box align="stretch" gap={4}>
        {cards.map((card) => (
          <Box className={CARD_CLASS} key={card.key}>
            <Skeleton height={82} width="100%" />
          </Box>
        ))}
      </Box>
    );
  }

  return (
    <Box align="stretch" gap={4}>
      {cards.map((card) => {
        const chartData = card.segments.map((segment) => ({
          name: segment.name,
          value: segment.value,
          status: SEGMENT_STATUS[segment.id],
        }));

        return (
          <Box
            align="center"
            className={CARD_CLASS}
            data-testid="dq-summary-card"
            key={card.key}>
            {/* The card is the @container, so the row that stacks sits inside
                it. The title wraps first (shrink-100), then the donut shrinks;
                below 240px of content (the card's own padding is excluded) the
                Total Tests row no longer fits, so the card stacks and the donut
                wraps under the legend. */}
            <Box
              align="center"
              className="tw:w-full tw:min-w-0 tw:@max-[15rem]:flex-col tw:@max-[15rem]:items-stretch"
              gap={4}
              justify="between">
              <Box className="tw:shrink-100" direction="col" gap={2}>
                <Typography size="text-xs" weight="semibold">
                  {card.title}
                </Typography>
                <Typography size="text-xl" weight="semibold">
                  {formatNumberWithComma(card.value)}
                </Typography>
              </Box>
              <Box
                align="center"
                className="tw:min-w-0 tw:@max-[15rem]:flex-wrap"
                gap={3}>
                {card.key === TestSummaryCardKey.TotalTests && (
                  <Box direction="col" gap={2}>
                    {chartData.map((item, index) => {
                      const backgroundColor = chartColor(
                        palette,
                        index,
                        item.status
                      );

                      return (
                        <Box align="center" gap={2} key={item.name}>
                          <span
                            className="tw:size-2 tw:shrink-0 tw:rounded-full"
                            style={{ backgroundColor }} // style-guard-allow: per-series chart palette colour
                          />
                          <Typography className="tw:text-xs tw:font-medium tw:leading-4 tw:text-tertiary">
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
                  ariaLabel={card.title}
                  chartData={chartData}
                  percentage={card.percentage}
                  size={100}
                />
              </Box>
            </Box>
          </Box>
        );
      })}
    </Box>
  );
};

export default DqSummaryPanel;
