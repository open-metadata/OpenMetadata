/*
 *  Copyright 2025 Collate.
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
  ButtonUtility,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ChevronLeft,
  ChevronRight,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useEffect, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import Loader from '../../../../common/Loader/Loader';
import {
  DimensionalityHeatmapProps,
  HeatmapStatus,
} from './DimensionalityHeatmap.interface';
import {
  generateDateRange,
  getDateLabel,
  getStatusLabel,
  transformDimensionResultsToHeatmapData,
} from './DimensionalityHeatmap.utils';
import { HeatmapCellTooltip } from './HeatmapCellTooltip.component';
import { useScrollIndicator } from './useScrollIndicator.hook';

const STATUS_CLASS: Record<HeatmapStatus, string> = {
  success: 'tw:border-utility-success-500 tw:bg-utility-success-50',
  failed: 'tw:border-utility-error-400 tw:bg-utility-error-100',
  aborted: 'tw:border-utility-warning-400 tw:bg-utility-warning-100',
  'no-data': 'tw:border-utility-gray-400 tw:bg-utility-gray-50',
};

// Fade the cells out under the scroll indicators with a mask rather than a
// gradient overlay, so the edge blends into whatever surface hosts the heatmap
// without naming a colour. The fade widths are set on the wrapper only while
// the matching indicator shows.
// Tailwind scans source for whole class tokens, so this arbitrary value stays on one line.
/* eslint-disable max-len */
const SCROLL_MASK_CLASS =
  'tw:[mask-image:linear-gradient(to_right,transparent_0,transparent_calc(var(--heatmap-fade-left,0px)*0.6),black_var(--heatmap-fade-left,0px),black_calc(100%-var(--heatmap-fade-right,0px)),transparent_calc(100%-var(--heatmap-fade-right,0px)*0.6),transparent_100%)]';
/* eslint-enable max-len */

const CELL_CLASS = [
  'tw:relative tw:h-5 tw:w-11 tw:shrink-0 tw:cursor-default tw:rounded-sm tw:border',
  'tw:transition-all tw:duration-150 tw:in-[.is-scrolling]:pointer-events-none',
  'tw:hover:z-1 tw:hover:opacity-85 tw:hover:shadow-sm',
].join(' ');

const SCROLL_INDICATOR_CLASS =
  'tw:pointer-events-none tw:absolute tw:inset-y-0 tw:z-1 tw:flex tw:w-15 tw:items-center tw:*:pointer-events-auto';

const LEGEND: { status: HeatmapStatus; label: string }[] = [
  { status: 'success', label: 'label.success' },
  { status: 'failed', label: 'label.failed' },
  { status: 'aborted', label: 'label.aborted' },
  { status: 'no-data', label: 'label.no-data' },
];

const DimensionalityHeatmap = ({
  data,
  startDate,
  endDate,
  isLoading = false,
}: DimensionalityHeatmapProps) => {
  const { t } = useTranslation();
  const containerRef = useRef<HTMLDivElement>(null);

  const dateRange = useMemo(
    () => generateDateRange(startDate, endDate),
    [startDate, endDate]
  );

  const heatmapData = useMemo(
    () => transformDimensionResultsToHeatmapData(data, startDate, endDate),
    [data, startDate, endDate]
  );

  const {
    showLeftIndicator,
    showRightIndicator,
    handleScrollLeft,
    handleScrollRight,
  } = useScrollIndicator(containerRef, [heatmapData]);

  useEffect(() => {
    if (containerRef.current) {
      containerRef.current.scrollLeft = containerRef.current.scrollWidth;
    }
  }, [startDate, endDate]);

  if (isLoading) {
    return <Loader size="small" />;
  }

  if (!data || data.length === 0) {
    return (
      <div className="dimensionality-heatmap__empty tw:flex tw:items-center tw:justify-center tw:p-10 tw:text-center">
        <Typography as="span" className="tw:text-body tw:text-tertiary">
          {t('message.no-data-available')}
        </Typography>
      </div>
    );
  }

  return (
    <div
      aria-label={t('label.dimensionality')}
      className="dimensionality-heatmap tw:w-full">
      <div className="dimensionality-heatmap__layout tw:flex">
        <div className="dimensionality-heatmap__labels-column tw:w-37.5 tw:shrink-0">
          <div className="dimensionality-heatmap__header-corner tw:flex tw:h-7.5 tw:items-end tw:pb-0.5" />
          {heatmapData.map((row) => (
            <Tooltip
              arrow
              excludeTriggerFromTabOrder
              key={row.dimensionValue}
              title={row.dimensionValue}
              triggerClassName="tw:flex">
              <div className="dimensionality-heatmap__dimension-label tw:mb-1 tw:block tw:h-5 tw:cursor-default tw:truncate tw:pr-5 tw:text-xs tw:leading-5 tw:font-medium tw:text-primary">
                {row.dimensionValue}
              </div>
            </Tooltip>
          ))}
        </div>

        <div
          className={classNames(
            'dimensionality-heatmap__scroll-wrapper tw:relative tw:flex-1 tw:overflow-hidden',
            {
              'tw:[--heatmap-fade-left:calc(var(--tw-spacing)*15)]':
                showLeftIndicator,
              'tw:[--heatmap-fade-right:calc(var(--tw-spacing)*15)]':
                showRightIndicator,
            }
          )}>
          {showLeftIndicator && (
            <div
              className={classNames(
                'dimensionality-heatmap__scroll-indicator dimensionality-heatmap__scroll-indicator--left tw:left-0 tw:justify-start tw:pl-2',
                SCROLL_INDICATOR_CLASS
              )}>
              <ButtonUtility
                aria-label={`${t('label.scroll')} ${t('label.left')}`}
                color="secondary"
                icon={ChevronLeft}
                size="lg"
                onPress={handleScrollLeft}
              />
            </div>
          )}

          <div
            className={classNames(
              'dimensionality-heatmap__scroll-container tw:overflow-x-auto tw:overflow-y-hidden',
              SCROLL_MASK_CLASS
            )}
            ref={containerRef}>
            <div className="dimensionality-heatmap__header-row tw:mb-1 tw:flex tw:gap-1">
              {dateRange.map((date) => (
                <div
                  aria-label={getDateLabel(date)}
                  className="dimensionality-heatmap__header-cell tw:flex tw:h-7.5 tw:w-11 tw:shrink-0 tw:items-center tw:justify-center tw:whitespace-nowrap tw:pb-0.5 tw:text-xs tw:font-medium"
                  key={date}>
                  {getDateLabel(date)}
                </div>
              ))}
            </div>

            {heatmapData.map((row) => (
              <div
                className="dimensionality-heatmap__data-row tw:mb-1 tw:flex tw:gap-1 tw:last:mb-0"
                key={`row-${row.dimensionValue}`}>
                {row.cells.map((cell) => (
                  <Tooltip
                    excludeTriggerFromTabOrder
                    containerClassName="tw:bg-transparent tw:p-0 tw:shadow-none"
                    key={`${cell.dimensionValue}-${cell.date}`}
                    placement="top"
                    title={<HeatmapCellTooltip cell={cell} />}
                    triggerClassName="tw:inline-flex">
                    <div
                      aria-label={`${cell.dimensionValue}, ${getDateLabel(
                        cell.date
                      )}: ${getStatusLabel(cell.status, t)}`}
                      className={classNames(
                        `dimensionality-heatmap__cell dimensionality-heatmap__cell--${cell.status}`,
                        CELL_CLASS,
                        STATUS_CLASS[cell.status]
                      )}
                    />
                  </Tooltip>
                ))}
              </div>
            ))}
          </div>

          {showRightIndicator && (
            <div
              className={classNames(
                'dimensionality-heatmap__scroll-indicator dimensionality-heatmap__scroll-indicator--right tw:right-0 tw:justify-end tw:pr-2',
                SCROLL_INDICATOR_CLASS
              )}>
              <ButtonUtility
                aria-label={`${t('label.view')} ${t('label.more')}`}
                color="secondary"
                icon={ChevronRight}
                size="lg"
                onPress={handleScrollRight}
              />
            </div>
          )}
        </div>
      </div>

      <div className="dimensionality-heatmap__legend tw:mt-4 tw:ml-38.5 tw:flex tw:flex-wrap tw:items-center tw:gap-6">
        {LEGEND.map(({ status, label }) => (
          <div
            className="dimensionality-heatmap__legend-item tw:flex tw:items-center tw:gap-1.5 tw:text-xs tw:font-medium tw:text-secondary"
            key={status}>
            <div
              className={classNames(
                `dimensionality-heatmap__legend-box dimensionality-heatmap__legend-box--${status}`,
                'tw:h-2.25 tw:w-2.75 tw:shrink-0 tw:rounded-xs tw:border',
                STATUS_CLASS[status]
              )}
            />
            <Typography as="span" className="tw:text-body">
              {t(label)}
            </Typography>
          </div>
        ))}
      </div>
    </div>
  );
};

export default DimensionalityHeatmap;
