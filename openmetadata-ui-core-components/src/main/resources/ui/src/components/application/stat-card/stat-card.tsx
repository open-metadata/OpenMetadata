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
import type { FC, ReactNode } from 'react';
import { cx } from '@/utils/cx';
import { Badge } from '../../base/badges/badges';
import { Box } from '../../base/box/box';
import { Card } from '../../base/card/card';
import { FeaturedIcon } from '../../foundations/featured-icon/featured-icon';
import { Typography } from '../../foundations/typography';

export type StatCardTone =
  | 'neutral'
  | 'brand'
  | 'success'
  | 'warning'
  | 'error';

/**
 * 'flat' is deliberately separate from 'down': a zero delta rendered in the
 * down palette reads as a drop.
 */
export type StatCardTrendDirection = 'up' | 'down' | 'flat';

/** Maps a signed delta to a trend direction. 0, null and undefined are flat. */
export const statCardTrendDirection = (
  delta?: number | null
): StatCardTrendDirection => {
  if (!delta) {
    return 'flat';
  }

  return delta > 0 ? 'up' : 'down';
};

const TREND_BADGE_COLOR: Record<
  StatCardTrendDirection,
  'success' | 'error' | 'gray'
> = {
  up: 'success',
  down: 'error',
  flat: 'gray',
};

const TONE_ICON_COLOR: Record<
  StatCardTone,
  'brand' | 'gray' | 'success' | 'warning' | 'error'
> = {
  neutral: 'gray',
  brand: 'brand',
  success: 'success',
  warning: 'warning',
  error: 'error',
};

const TONE_VALUE_CLASS: Record<StatCardTone, string> = {
  neutral: 'tw:text-primary',
  brand: 'tw:text-utility-brand-600',
  success: 'tw:text-utility-success-600',
  warning: 'tw:text-utility-warning-600',
  error: 'tw:text-utility-error-600',
};

export interface StatCardProps {
  /** What the number counts, e.g. "Active policies". */
  label: ReactNode;
  /** The stat itself; format it before passing (the card never coerces). */
  value: ReactNode;
  /** Secondary line under the value, e.g. "vs. previous period". */
  description?: ReactNode;
  /**
   * Colours the value and the icon tile. Status tones are for stats that are
   * themselves a judgement (failures, violations) — not for decoration.
   * @default 'neutral'
   */
  tone?: StatCardTone;
  /** Icon for the tile beside the label. */
  icon?: FC<{ className?: string }>;
  /** Delta pill on the right, e.g. { direction: 'up', label: '+12%' }. */
  trend?: { direction: StatCardTrendDirection; label: string };
  /** Extra content under the description, e.g. a progress bar. */
  children?: ReactNode;
  className?: string;
  'data-testid'?: string;
}

/**
 * A metric tile: label, prominent value, and optionally an icon, a trend
 * pill and a description. One stat per card; several side by side make a
 * stat row.
 */
export const StatCard = ({
  label,
  value,
  description,
  tone = 'neutral',
  icon,
  trend,
  children,
  className,
  'data-testid': dataTestId,
}: StatCardProps) => (
  <Card className={cx('tw:flex-1', className)} data-testid={dataTestId}>
    <Card.Content className="tw:flex tw:flex-col tw:gap-1.5">
      <Box align="center" gap={2}>
        {icon && (
          <FeaturedIcon
            color={TONE_ICON_COLOR[tone]}
            icon={icon}
            shape="square"
            size="sm"
            theme="light"
          />
        )}
        <Typography color="secondary" size="text-sm" weight="medium">
          {label}
        </Typography>
        {trend && (
          <Badge
            className="tw:ml-auto"
            color={TREND_BADGE_COLOR[trend.direction]}
            size="sm"
            type="pill-color">
            {trend.label}
          </Badge>
        )}
      </Box>
      <Typography
        className={cx('tw:tabular-nums', TONE_VALUE_CLASS[tone])}
        size="display-xs"
        weight="semibold">
        {value}
      </Typography>
      {description && (
        <Typography color="quaternary" size="text-xs">
          {description}
        </Typography>
      )}
      {children}
    </Card.Content>
  </Card>
);
