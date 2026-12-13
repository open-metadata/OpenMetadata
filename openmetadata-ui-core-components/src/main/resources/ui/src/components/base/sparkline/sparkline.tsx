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
import { useId } from 'react';
import { defaultColors } from '@/colors';

export type SparklineTone = 'brand' | 'gray' | 'success' | 'warning' | 'error';

// Series colours are the same in light and dark, as everywhere in the core
// charts — the chart theme only covers the chrome, never the series.
const TONE_COLOR: Record<SparklineTone, string> = {
  brand: defaultColors.brand[600],
  error: defaultColors.error[500],
  gray: defaultColors.gray[400],
  success: defaultColors.success[600],
  warning: defaultColors.warning[500],
};

export interface SparklineProps {
  /** Points oldest first. An empty array renders an empty, labelled box. */
  data: number[];
  /** @default 'brand' */
  tone?: SparklineTone;
  /** Chart-series colour override; wins over `tone`. */
  color?: string;
  /**
   * A numeric width renders a fixed-size SVG (e.g. a table cell). A string
   * width such as '100%' lets the SVG flex to its container — the geometry is
   * computed in a fixed coordinate space and stretched via the viewBox, so
   * the line never overflows a narrow card.
   * @default '100%'
   */
  width?: number | string;
  /** @default 40 */
  height?: number;
  /** The sparkline is one image to assistive tech; say what it shows. */
  ariaLabel: string;
  className?: string;
}

// Coordinate-space width used for point math and the viewBox when the
// rendered width is responsive (a string).
const COORD_WIDTH = 300;
const PAD_Y = 4;

/**
 * A compact SVG trend line with a gradient fill. Deliberately not a chart:
 * no axes, grid, tooltip or echarts payload, so it is cheap enough to render
 * per table row. For a trend that needs interaction or a reference line, use
 * the charts package instead.
 */
export const Sparkline = ({
  data,
  tone = 'brand',
  color,
  width = '100%',
  height = 40,
  ariaLabel,
  className,
}: SparklineProps) => {
  // Per-instance gradient id so two sparklines on one page don't resolve
  // their `url(#...)` fill against each other's `<defs>`.
  const gradientId = `sparkline-${useId().replace(/:/g, '')}`;

  if (data.length === 0) {
    return (
      <div
        aria-label={ariaLabel}
        className={className}
        role="img"
        style={{ height, width }}
      />
    );
  }

  const stroke = color ?? TONE_COLOR[tone];
  const coordWidth = typeof width === 'number' ? width : COORD_WIDTH;
  // A single point has no extent to draw; repeat it so the first value of a
  // new series renders as a flat line rather than a blank box.
  const series = data.length === 1 ? [data[0], data[0]] : data;
  const max = Math.max(...series);
  const min = Math.min(...series);
  const range = max - min || 1;
  const step = coordWidth / (series.length - 1);
  const innerHeight = height - PAD_Y * 2;

  const points = series
    .map((value, index) => {
      const x = index * step;
      const y = PAD_Y + innerHeight - ((value - min) / range) * innerHeight;

      return `${x},${y}`;
    })
    .join(' ');

  const areaPoints = `${points} ${
    (series.length - 1) * step
  },${height} 0,${height}`;

  return (
    <svg
      aria-label={ariaLabel}
      className={className}
      height={height}
      preserveAspectRatio="none"
      role="img"
      style={{ display: 'block', maxWidth: '100%' }}
      viewBox={`0 0 ${coordWidth} ${height}`}
      width={width}>
      <defs>
        <linearGradient id={gradientId} x1="0" x2="0" y1="0" y2="1">
          <stop offset="0%" stopColor={stroke} stopOpacity={0.25} />
          <stop offset="100%" stopColor={stroke} stopOpacity={0} />
        </linearGradient>
      </defs>
      <polygon fill={`url(#${gradientId})`} points={areaPoints} />
      <polyline
        fill="none"
        points={points}
        stroke={stroke}
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={1.75}
        // preserveAspectRatio="none" stretches x and y unevenly; keep the
        // stroke at 1.75 screen pixels regardless of the stretch.
        vectorEffect="non-scaling-stroke"
      />
    </svg>
  );
};
