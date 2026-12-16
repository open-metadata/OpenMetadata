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
import { Badge, FeaturedIcon } from '@openmetadata/ui-core-components';
import { BarChart01 } from '@openmetadata/ui-core-components/icons';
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
 * Collapses when the table has no usage recorded.
 */
export const TableUsageStrip = ({ usageSummary }: TableUsageStripProps) => {
  const { t } = useTranslation();

  if (!usageSummary) {
    return null;
  }

  const percentile =
    Math.round((usageSummary.weeklyStats?.percentileRank ?? 0) * 10) / 10;
  // A `date` field arrives as `YYYY-MM-DD`, which parses as UTC midnight.
  const asOf = formatDate(new Date(usageSummary.date).getTime(), true);

  const counts = [
    {
      key: 'daily',
      count: usageSummary.dailyStats.count,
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
    <div
      className="tw:-mx-5 tw:-mb-5 tw:flex tw:flex-wrap tw:items-center tw:justify-between tw:gap-4 tw:border-t tw:border-secondary tw:px-5 tw:py-3"
      data-testid="table-usage-strip">
      <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-3">
        <FeaturedIcon
          color="brand"
          icon={BarChart01}
          shape="square"
          size="sm"
          theme="light"
        />
        <span className="tw:text-sm tw:font-semibold tw:text-secondary">
          {`${t('label.query-usage')}:`}
        </span>
        <dl className="tw:m-0 tw:flex tw:flex-wrap tw:items-center">
          {counts.map(({ key, count, label }) => (
            <div
              className="tw:flex tw:flex-row-reverse tw:items-baseline tw:gap-2 tw:border-secondary tw:px-4 tw:first:pl-0 tw:not-first:border-l"
              data-testid={`usage-${key}`}
              key={key}>
              <dt className="tw:text-sm tw:text-tertiary">{label}</dt>
              <dd className="tw:m-0 tw:text-sm tw:font-semibold tw:text-primary">
                {formatNumberWithComma(count ?? 0)}
              </dd>
            </div>
          ))}
        </dl>
      </div>
      <div className="tw:flex tw:items-center tw:gap-2">
        <span className="tw:text-sm tw:text-tertiary" data-testid="usage-as-of">
          {t('label.as-of-date', { date: asOf })}
        </span>
        <span aria-hidden className="tw:text-sm tw:text-quaternary">
          ·
        </span>
        <span className="tw:text-sm tw:text-tertiary">{t('label.usage')}</span>
        <Badge
          color="gray"
          data-testid="usage-percentile"
          size="sm"
          type="pill-color">
          {t('label.ordinal-percentile', {
            number: percentile,
            ordinal: ordinalize(percentile),
          })}
        </Badge>
      </div>
    </div>
  );
};
