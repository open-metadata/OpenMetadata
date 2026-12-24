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
import {
  Badge,
  Box,
  FeaturedIcon,
  Typography,
} from '@openmetadata/ui-core-components';
import { QueryUsage } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { UsageDetails } from '../../../generated/entity/data/table';
import { formatDate } from '../../../utils/date-time/DateTimeUtils';
import { formatNumberWithComma } from '../../../utils/NumberUtils';
import { ordinalize } from '../../../utils/StringUtils';

interface TableUsageStripProps {
  usageSummary?: UsageDetails;
}

/**
 * The table's query counts for the day, week and month ending on the usage
 * summary's date, with its usage percentile. The date is shown because the
 * server keeps returning the last recorded summary after ingestion stops.
 * Collapses when the table has no usage recorded: for such a table the server
 * sends an all-zero summary dated today rather than none, so zero counts in
 * every period count as no usage.
 */
export const TableUsageStrip = ({ usageSummary }: TableUsageStripProps) => {
  const { t } = useTranslation();

  const hasUsage = [
    usageSummary?.dailyStats?.count,
    usageSummary?.weeklyStats?.count,
    usageSummary?.monthlyStats?.count,
  ].some((count) => (count ?? 0) > 0);

  if (!usageSummary || !hasUsage) {
    return null;
  }

  // A whole number: ordinal suffixes do not apply to decimals ("68.4th").
  const percentile = Math.round(usageSummary.weeklyStats?.percentileRank ?? 0);
  // A `date` field arrives as `YYYY-MM-DD`, which parses as UTC midnight.
  const asOf = formatDate(new Date(usageSummary.date).getTime(), true);

  const counts = [
    {
      key: 'daily',
      count: usageSummary.dailyStats?.count,
      label: t('label.last-24-hours'),
    },
    {
      key: 'weekly',
      count: usageSummary.weeklyStats?.count,
      label: t('label.last-7-days'),
    },
    {
      key: 'monthly',
      count: usageSummary.monthlyStats?.count,
      label: t('label.last-30-days'),
    },
  ];

  return (
    <Box
      align="center"
      className="tw:-mx-5 tw:-mb-5 tw:border-t tw:border-secondary tw:px-5 tw:py-3"
      data-testid="table-usage-strip"
      gap={4}
      justify="between"
      wrap="wrap">
      <Box align="center" gap={3} wrap="wrap">
        <FeaturedIcon
          className="tw:size-6 tw:shrink-0 tw:text-fg-tertiary"
          color="gray"
          icon={QueryUsage}
          shape="square"
          size="sm"
          theme="light"
        />
        <Typography size="text-sm" weight="semibold">
          {`${t('label.query-usage')}:`}
        </Typography>
        <Box align="center" wrap="wrap">
          {/* Value before label in the DOM too, so it reads as it shows. */}
          {counts.map(({ key, count, label }) => (
            <Box
              align="baseline"
              className="tw:border-secondary tw:px-4 tw:first:pl-0 tw:not-first:border-l"
              data-testid={`usage-${key}`}
              gap={2}
              key={key}>
              <Typography size="text-sm" weight="semibold">
                {formatNumberWithComma(count ?? 0)}
              </Typography>
              <Typography color="secondary" size="text-sm">
                {label}
              </Typography>
            </Box>
          ))}
        </Box>
      </Box>
      <Box align="center" gap={2}>
        <Typography color="secondary" data-testid="usage-as-of" size="text-sm">
          {t('label.as-of-date', { date: asOf })}
        </Typography>
        <Typography aria-hidden color="quaternary" size="text-sm">
          ·
        </Typography>
        <Typography color="secondary" size="text-sm">
          {t('label.usage')}
        </Typography>
        <Badge
          color="gray"
          data-testid="usage-percentile"
          size="sm"
          type="pill-color">
          {t('label.ordinal-percentile', {
            number: formatNumberWithComma(percentile),
            ordinal: ordinalize(percentile),
          })}
        </Badge>
      </Box>
    </Box>
  );
};
